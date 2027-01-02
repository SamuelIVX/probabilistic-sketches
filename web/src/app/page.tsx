"use client";

import * as React from "react";
import { Download, Play, Upload } from "lucide-react";
import {
  Area,
  AreaChart,
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  Line,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { SketchTooltip } from "@/components/sketch-tooltip";
import { StatCard } from "@/components/stat-card";
import { ThemeToggle } from "@/components/theme-toggle";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { Slider } from "@/components/ui/slider";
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
  decodeBase64,
  detectPsk1Kind,
  encodeBase64,
  JsonSketchExport,
  MAX_SNAPSHOT_BYTES,
  SketchIO,
  SketchKind,
} from "@/lib/sketch-io";
import {
  SequentialStream,
  SplittableRandom,
  UniformStream,
  ZipfianStream,
} from "@/lib/streams";

const sketches = [
  { value: "cms", label: "Count-Min Sketch", family: "Frequency" },
  { value: "hll", label: "HyperLogLog", family: "Cardinality" },
  { value: "hllpp", label: "HyperLogLog++", family: "Cardinality" },
  { value: "tdigest", label: "t-digest", family: "Quantiles" },
  { value: "bloom", label: "Bloom Filter", family: "Membership" },
  { value: "cbf", label: "Counting Bloom Filter", family: "Membership" },
  { value: "cuckoo", label: "Cuckoo Filter", family: "Membership" },
] as const;

type SketchValue = (typeof sketches)[number]["value"];
type HllBackendChoice = "BYTE" | "PACKED" | "SPARSE";
type ScaleChoice = "K0" | "K1" | "K2";
type BucketChoice = "2" | "4" | "8";
type StreamSourceType = "uniform" | "zipfian" | "sequential";

const MAX_ITEMS = 1_000_000;

interface FilterSpecItem {
  label: string;
  value: string;
  note: string;
}

interface HeavyHitterRow {
  rank: number;
  keyHex: string;
  estimate: string;
}

function bytesToHex(bytes: Uint8Array): string {
  let hex = "";
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, "0");
  }
  return hex;
}

function hexToBytes(hex: string): Uint8Array {
  const bytes = new Uint8Array(hex.length / 2);
  for (let i = 0; i < hex.length; i += 2) {
    bytes[i / 2] = parseInt(hex.slice(i, i + 2), 16);
  }
  return bytes;
}

function formatBytes(bytes: bigint | number): string {
  const n = typeof bytes === "bigint" ? Number(bytes) : bytes;
  if (n < 1024) return `${n.toLocaleString()} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}

function countSetBits64(v: bigint): number {
  let x = v & BigInt("0xffffffffffffffff");
  let count = 0;
  while (x !== BigInt(0)) {
    x &= x - BigInt(1);
    count++;
  }
  return count;
}

interface FilterChartDatum {
  label: string;
  count: number;
  note: string;
  highlight?: boolean;
}

interface RunMeta {
  streamType: StreamSourceType;
  streamSeed: number;
  hllM: number;
  fpRate: number;
  tdScale: ScaleChoice;
  tdCompression: number;
  topK: number;
}

function formatSpaceRatio(ratio: number): string {
  if (ratio >= 1) return `${ratio.toFixed(1)}× smaller`;
  return `${(1 / ratio).toFixed(1)}× larger`;
}

function formatBound(value: number): string {
  return value.toLocaleString(undefined, { maximumFractionDigits: 3 });
}

function formatKeyShort(hex: string): string {
  if (hex.length <= 16) return `0x${hex}`;
  return `0x${hex.slice(0, 6)}…${hex.slice(-6)}`;
}

function BrandMark() {
  return (
    <div
      className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md bg-primary text-primary-foreground"
      aria-hidden="true"
    >
      <svg width="16" height="16" viewBox="0 0 16 16" fill="none">
        <rect x="2" y="2" width="3.5" height="3.5" rx="0.75" fill="currentColor" fillOpacity="0.95" />
        <rect x="6.5" y="2" width="3.5" height="3.5" rx="0.75" fill="currentColor" fillOpacity="0.55" />
        <rect x="11" y="2" width="3" height="3.5" rx="0.75" fill="currentColor" fillOpacity="0.28" />
        <rect x="2" y="6.5" width="3.5" height="3" rx="0.75" fill="currentColor" fillOpacity="0.45" />
        <rect x="6.5" y="6.5" width="3.5" height="3" rx="0.75" fill="currentColor" fillOpacity="0.95" />
        <rect x="11" y="6.5" width="3" height="3" rx="0.75" fill="currentColor" fillOpacity="0.6" />
        <rect x="2" y="10.5" width="3.5" height="3.5" rx="0.75" fill="currentColor" fillOpacity="0.25" />
        <rect x="6.5" y="10.5" width="3.5" height="3.5" rx="0.75" fill="currentColor" fillOpacity="0.5" />
        <rect x="11" y="10.5" width="3" height="3.5" rx="0.75" fill="currentColor" fillOpacity="0.95" />
      </svg>
    </div>
  );
}

export default function Dashboard() {
  const [sketchType, setSketchType] = React.useState<SketchValue>("cms");
  const [epsilon, setEpsilon] = React.useState(0.01);
  const [delta, setDelta] = React.useState(0.01);
  const [topK, setTopK] = React.useState(10);
  const [hllPrecision, setHllPrecision] = React.useState(12);
  const [hllBackend, setHllBackend] = React.useState<HllBackendChoice>("PACKED");
  const [tdCompression, setTdCompression] = React.useState(100);
  const [tdScale, setTdScale] = React.useState<ScaleChoice>("K1");
  const [fpRate, setFpRate] = React.useState(0.01);
  const [cuckooBucketSize, setCuckooBucketSize] = React.useState<BucketChoice>("4");
  const [streamCount, setStreamCount] = React.useState(10000);
  const [streamType, setStreamType] = React.useState<StreamSourceType>("uniform");
  const [streamSeed, setStreamSeed] = React.useState(42);

  const isHll = sketchType === "hll" || sketchType === "hllpp";
  const isTdigest = sketchType === "tdigest";
  const isFilter = sketchType === "bloom" || sketchType === "cbf" || sketchType === "cuckoo";
  const hllM = 1 << hllPrecision;
  const hllStdErr = 1.04 / Math.sqrt(hllM);

  const dims = React.useMemo(() => {
    try {
      return CmsDimensions.of(epsilon, delta);
    } catch {
      return CmsDimensions.of(0.01, 0.01);
    }
  }, [epsilon, delta]);

  const [sketch, setSketch] = React.useState<CountMinSketch | null>(null);
  const [lastHll, setLastHll] = React.useState<HyperLogLog | null>(null);
  const [lastDigest, setLastDigest] = React.useState<MergingDigest | null>(null);
  const [lastBloom, setLastBloom] = React.useState<BloomFilter | null>(null);
  const [ioMessage, setIoMessage] = React.useState<string | null>(null);
  const [ioError, setIoError] = React.useState<string | null>(null);
  const [runError, setRunError] = React.useState<string | null>(null);
  const fileInputRef = React.useRef<HTMLInputElement | null>(null);

  const [cmsSeries, setCmsSeries] = React.useState<
    Array<{ bucket: string; overCount: number; bound: number }>
  >([]);
  const [heavyHitters, setHeavyHitters] = React.useState<HeavyHitterRow[]>([]);
  const [hllEstimate, setHllEstimate] = React.useState(0);
  const [hllSparse, setHllSparse] = React.useState(false);
  const [hllSeries, setHllSeries] = React.useState<
    Array<{ step: string; relErrorPct: number; boundPct: number }>
  >([]);
  const [hllHist, setHllHist] = React.useState<
    Array<{ rho: string; count: number; sharePct: number }>
  >([]);
  const [tdSeries, setTdSeries] = React.useState<Array<{ q: string; rankErrPct: number }>>([]);
  const [tdCentroids, setTdCentroids] = React.useState<Array<{ mean: string; weight: number }>>([]);
  const [tdCentroidCount, setTdCentroidCount] = React.useState(0);
  const [filterSeries, setFilterSeries] = React.useState<Array<{ metric: string; pct: number }>>([]);
  const [filterSpecs, setFilterSpecs] = React.useState<FilterSpecItem[]>([]);
  const [filterChart, setFilterChart] = React.useState<{
    title: string;
    subtitle: string;
    data: FilterChartDatum[];
  } | null>(null);
  const [runMeta, setRunMeta] = React.useState<RunMeta | null>(null);
  const [distinctCount, setDistinctCount] = React.useState(0);
  const [totalIngested, setTotalIngested] = React.useState(0);
  const [measuredError, setMeasuredError] = React.useState(0);
  const [predictedError, setPredictedError] = React.useState(0);
  const [sketchBytes, setSketchBytes] = React.useState(BigInt(0));
  const [exactBytes, setExactBytes] = React.useState(BigInt(0));
  const [hoveredCell, setHoveredCell] = React.useState<{
    row: number;
    col: number;
    value: bigint;
  } | null>(null);

  const inspect = React.useMemo(() => {
    if (!sketch) return null;
    const rows = Math.min(sketch.depth(), 8);
    const cols = Math.min(sketch.width(), 12);
    const cells: Array<{ row: number; col: number; value: bigint }> = [];
    let max = BigInt(0);
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const value = sketch.cellAt(r, c);
        cells.push({ row: r, col: c, value });
        if (value > max) max = value;
      }
    }
    return { rows, cols, cells, max, depth: sketch.depth(), width: sketch.width() };
  }, [sketch]);

  const clearResults = () => {
    setSketch(null);
    setLastHll(null);
    setLastDigest(null);
    setLastBloom(null);
    setCmsSeries([]);
    setHeavyHitters([]);
    setHllEstimate(0);
    setHllSparse(false);
    setHllSeries([]);
    setHllHist([]);
    setTdSeries([]);
    setTdCentroids([]);
    setTdCentroidCount(0);
    setFilterSeries([]);
    setFilterSpecs([]);
    setFilterChart(null);
    setRunMeta(null);
    setDistinctCount(0);
    setTotalIngested(0);
    setMeasuredError(0);
    setPredictedError(0);
    setSketchBytes(BigInt(0));
    setExactBytes(BigInt(0));
    setHoveredCell(null);
  };

  const handleRun = React.useCallback(() => {
    setRunError(null);
    setIoError(null);
    setIoMessage(null);
    setHoveredCell(null);

    if (!Number.isSafeInteger(streamSeed)) {
      setRunError("Seed must be a safe integer.");
      return;
    }
    if (!Number.isSafeInteger(streamCount) || streamCount < 0 || streamCount > MAX_ITEMS) {
      setRunError(`Items (N) must be an integer between 0 and ${MAX_ITEMS.toLocaleString()}.`);
      return;
    }
    const hasher = new Murmur3_128(BigInt(streamSeed));

    if (isFilter) {
      if (streamCount === 0) {
        clearResults();
        setRunError("Filters require at least 1 item (N >= 1).");
        return;
      }
      setSketch(null);
      setLastHll(null);
      setLastDigest(null);
      const inserted = streamCount;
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
        const words = bf.copyWords();
        let setBits = 0;
        for (let i = 0; i < words.length; i++) setBits += countSetBits64(words[i]);
        const totalBits = Number(bf.bitCount());
        const unsetBits = Math.max(0, totalBits - setBits);
        const fillPct = totalBits > 0 ? (setBits / totalBits) * 100 : 0;
        const theoreticalFpPct =
          Math.pow(1 - Math.exp((-bf.hashCount() * inserted) / Math.max(1, totalBits)), bf.hashCount()) * 100;
        setLastBloom(bf);
        setFilterSeries([
          { metric: "Empirical FP", pct: empPct },
          { metric: "Target FP", pct: targetPct },
        ]);
        setFilterSpecs([
          { label: "Bit fill ratio", value: `${fillPct.toFixed(1)}%`, note: `optimal ≈ 50% · ${setBits.toLocaleString()} set` },
          { label: "Hash functions", value: `k = ${bf.hashCount()}`, note: "Kirsch–Mitzenmacher" },
          { label: "Theoretical FP", value: `${theoreticalFpPct.toFixed(3)}%`, note: `${fp} / ${probeCount} neg probes` },
          { label: "Space ratio", value: formatSpaceRatio(ratio), note: `vs ${formatBytes(exactB)} modeled` },
        ]);
        setFilterChart({
          title: "Bit-array density (1s vs 0s)",
          subtitle: `Near 50% fill maximizes information entropy across ${totalBits.toLocaleString()} bits`,
          data: [
            { label: "Set (1)", count: setBits, note: `${fillPct.toFixed(1)}% of bit array`, highlight: true },
            { label: "Unset (0)", count: unsetBits, note: `${(100 - fillPct).toFixed(1)}% remaining` },
          ],
        });
        setRunMeta({ streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK });
        setMeasuredError(empPct);
        setPredictedError(targetPct);
        setDistinctCount(inserted);
        setTotalIngested(inserted);
        setSketchBytes(bf.sizeInBytes());
        setExactBytes(exactB);
        return;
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
        const buckets = [0, 0, 0, 0, 0, 0]; // 0, 1, 2, 3, 4, 5+
        let maxCounter = 0;
        let nonZeroSlots = 0;
        for (let i = 0; i < totalSlots; i++) {
          const val = cbf.counterAt(i);
          if (val > 0) nonZeroSlots++;
          if (val > maxCounter) maxCounter = val;
          buckets[val >= 5 ? 5 : val]++;
        }
        const headroom = 255 - maxCounter;
        setLastBloom(null);
        setFilterSeries([
          { metric: "Empirical FP", pct: empPct },
          { metric: "Target FP", pct: targetPct },
        ]);
        setFilterSpecs([
          { label: "Active slots", value: `${((nonZeroSlots / Math.max(1, totalSlots)) * 100).toFixed(1)}%`, note: `${nonZeroSlots.toLocaleString()} / ${totalSlots.toLocaleString()} > 0` },
          { label: "Max counter", value: `${maxCounter} / 255`, note: `${headroom} before overflow` },
          { label: "Hash functions", value: `k = ${cbf.hashCount()}`, note: "8-bit delete-safe rollback" },
          { label: "Space ratio", value: formatSpaceRatio(ratio), note: `vs ${formatBytes(exactB)} modeled` },
        ]);
        setFilterChart({
          title: "Slot counter distribution",
          subtitle: `Counts per 8-bit slot across ${totalSlots.toLocaleString()} slots (overflow guard at 255)`,
          data: ["0", "1", "2", "3", "4", "5+"].map((lbl, idx) => ({
            label: `c = ${lbl}`,
            count: buckets[idx],
            note: `${((buckets[idx] / Math.max(1, totalSlots)) * 100).toFixed(1)}% of all slots`,
            highlight: idx > 0,
          })),
        });
        setRunMeta({ streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK });
        setMeasuredError(empPct);
        setPredictedError(targetPct);
        setDistinctCount(inserted);
        setTotalIngested(inserted);
        setSketchBytes(cbf.sizeInBytes());
        setExactBytes(exactB);
        return;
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
      setLastBloom(null);
      setFilterSeries([
        { metric: "Empirical FP", pct: empPct },
        { metric: "Target FP", pct: targetPct },
      ]);
      setFilterSpecs([
        { label: "Fingerprint", value: `f = ${cp.fingerprintBits}-bit`, note: `${cf.bucketCount().toLocaleString()} × ${bucketSize} slots` },
        { label: "Load factor", value: `${(cf.loadFactor() * 100).toFixed(1)}%`, note: `${added.toLocaleString()} / ${totalSlots.toLocaleString()} slots` },
        { label: "Predicted FP", value: `${predictedAtLoadPct.toFixed(3)}%`, note: `${fp} / ${probeCount} neg probes` },
        { label: "Space ratio", value: formatSpaceRatio(ratio), note: `vs ${formatBytes(exactB)} modeled` },
      ]);
      setFilterChart({
        title: "Bucket slot occupancy",
        subtitle: `Used vs free slots across ${cf.bucketCount().toLocaleString()} buckets (${bucketSize} slots/bucket, delete-safe)`,
        data: [
          { label: "Occupied", count: added, note: `${(cf.loadFactor() * 100).toFixed(1)}% load factor`, highlight: true },
          { label: "Free", count: freeSlots, note: `${((freeSlots / Math.max(1, totalSlots)) * 100).toFixed(1)}% headroom` },
        ],
      });
      setRunMeta({ streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK });
      setMeasuredError(empPct);
      setPredictedError(targetPct);
      setDistinctCount(added);
      setTotalIngested(added);
      setSketchBytes(cf.sizeInBytes());
      setExactBytes(exactB);
      return;
    }

    if (isTdigest) {
      if (streamCount === 0) {
        clearResults();
        setRunError("t-digest requires at least 1 item (N >= 1).");
        return;
      }
      const digest = new MergingDigest(tdCompression, SCALE_FUNCTIONS[tdScale]);
      const oracle = new QuantileOracle();
      const rng = new SplittableRandom(streamSeed);
      setSketch(null);
      setLastHll(null);
      setLastBloom(null);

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
      const series = qs.map((q) => {
        const est = digest.quantile(q);
        const lo = oracle.cdfLower(est);
        const hi = oracle.cdf(est);
        const dist = q < lo ? lo - q : q > hi ? q - hi : 0;
        if (dist > maxRankErr) maxRankErr = dist;
        return { q: `p${q * 100}`, rankErrPct: Number((dist * 100).toFixed(3)) };
      });
      const cents = digest.centroids().map((c) => ({
        mean: c.mean.toFixed(1),
        weight: Number(c.weight.toFixed(1)),
      }));

      setLastDigest(digest);
      setTdSeries(series);
      setTdCentroids(cents);
      setTdCentroidCount(digest.centroidCount());
      setRunMeta({ streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK });
      setMeasuredError(Number((maxRankErr * 100).toFixed(3)));
      setPredictedError(0);
      setDistinctCount(digest.centroidCount());
      setTotalIngested(streamCount);
      setSketchBytes(digest.sizeInBytes());
      setExactBytes(oracle.sizeInBytes());
      return;
    }

    let stream: IterableIterator<Uint8Array>;
    if (streamType === "uniform") {
      stream = new UniformStream(streamSeed, 1_000_000).keys(streamCount);
    } else if (streamType === "zipfian") {
      stream = new ZipfianStream(streamSeed, 1_000_000, 1.0).keys(streamCount);
    } else {
      stream = new SequentialStream(streamSeed).keys(streamCount);
    }

    if (isHll) {
      const effectiveBackend =
        sketchType === "hll" && hllBackend === "SPARSE" ? "PACKED" : hllBackend;
      const hll =
        sketchType === "hllpp"
          ? HllPlusPlus.of(hllPrecision, effectiveBackend, hasher)
          : HyperLogLog.of(hllPrecision, effectiveBackend, hasher);
      setSketch(null);
      setLastDigest(null);
      setLastBloom(null);
      setLastHll(hll);

      const seen = new Set<string>();
      const checkpoints = Math.max(1, Math.floor(streamCount / 16));
      const series: Array<{ step: string; relErrorPct: number; boundPct: number }> = [];
      const boundPct = Number((hllStdErr * 100).toFixed(2));
      let count = 0;

      for (const key of stream) {
        hll.add(key);
        seen.add(bytesToHex(key));
        count++;
        if (count % checkpoints === 0 || count === streamCount) {
          const est = hll.estimateCardinality();
          const relPct = seen.size > 0 ? Math.abs(est - seen.size) / seen.size : 0;
          series.push({
            step: count >= 1000 ? `${(count / 1000).toFixed(count % 1000 === 0 ? 0 : 1)}k` : String(count),
            relErrorPct: Number((relPct * 100).toFixed(2)),
            boundPct,
          });
        }
      }

      const finalEst = hll.estimateCardinality();
      const relErr = seen.size > 0 ? Math.abs(finalEst - seen.size) / seen.size : 0;
      const buckets = new Map<number, number>();
      for (let i = 0; i < hll.registerCount(); i++) {
        const r = hll.getRegister(i);
        if (r > 0) buckets.set(r, (buckets.get(r) ?? 0) + 1);
      }
      const totalRegs = hll.registerCount();
      const hist = Array.from(buckets.entries())
        .sort((a, b) => a[0] - b[0])
        .map(([rho, cnt]) => ({
          rho: String(rho),
          count: cnt,
          sharePct: Number(((cnt / totalRegs) * 100).toFixed(2)),
        }));

      setHllEstimate(finalEst);
      setHllSparse(hll instanceof HllPlusPlus && hll.isSparse());
      setHllSeries(series);
      setHllHist(hist);
      setRunMeta({ streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK });
      setMeasuredError(Number((relErr * 100).toFixed(2)));
      setPredictedError(boundPct);
      setDistinctCount(seen.size);
      setTotalIngested(count);
      setSketchBytes(hll.sizeInBytes());
      setExactBytes(BigInt(seen.size) * BigInt(8));
      return;
    }

    // Count-Min Sketch
    const newSketch = new CountMinSketch(dims, hasher, topK, CmsBackend.LONG);
    const exact = new Map<string, number>();
    let count = 0;
    for (const key of stream) {
      newSketch.add(key);
      const hex = bytesToHex(key);
      exact.set(hex, (exact.get(hex) || 0) + 1);
      count++;
    }

    const bound = epsilon * streamCount;
    const bucketCount = 12;
    const keys = Array.from(exact.entries());
    const bucketSize = Math.max(1, Math.ceil(keys.length / bucketCount));
    const series: Array<{ bucket: string; overCount: number; bound: number }> = [];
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
      series.push({ bucket: `B${idx}`, overCount: bucketMax, bound });
    }

    const hitters: HeavyHitterRow[] = newSketch
      .heavyHitters()
      .sort((a, b) => (b[1] > a[1] ? 1 : b[1] < a[1] ? -1 : 0))
      .slice(0, 10)
      .map(([k, est], idx) => ({
        rank: idx + 1,
        keyHex: formatKeyShort(bytesToHex(k)),
        estimate: est.toString(),
      }));

    setSketch(newSketch);
    setLastHll(null);
    setLastDigest(null);
    setLastBloom(null);
    setCmsSeries(series);
    setHeavyHitters(hitters);
    setRunMeta({ streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK });
    setMeasuredError(maxMeasured);
    setPredictedError(bound);
    setDistinctCount(exact.size);
    setTotalIngested(count);
    setSketchBytes(newSketch.sizeInBytes());
    setExactBytes(BigInt(exact.size) * BigInt(16));
  }, [
    cuckooBucketSize,
    dims,
    epsilon,
    fpRate,
    hllBackend,
    hllM,
    hllPrecision,
    hllStdErr,
    isFilter,
    isHll,
    isTdigest,
    sketchType,
    streamCount,
    streamSeed,
    streamType,
    tdCompression,
    tdScale,
    topK,
  ]);

  // Auto-run default CMS once on mount so the dashboard opens populated.
  const didInitRef = React.useRef(false);
  React.useEffect(() => {
    if (didInitRef.current) return;
    didInitRef.current = true;
    handleRun();
  }, [handleRun]);

  const canExportPsk1 =
    (sketchType === "cms" && sketch !== null) ||
    (isHll && lastHll !== null) ||
    (isTdigest && lastDigest !== null) ||
    (sketchType === "bloom" && lastBloom !== null);

  const buildCurrentPsk1 = (): { kind: SketchKind; bytes: Uint8Array } | null => {
    if (sketchType === "cms" && sketch) return { kind: "cms", bytes: SketchIO.writeCms(sketch) };
    if (isHll && lastHll) return { kind: "hll", bytes: SketchIO.writeHll(lastHll) };
    if (isTdigest && lastDigest) return { kind: "tdigest", bytes: SketchIO.writeTDigest(lastDigest) };
    if (sketchType === "bloom" && lastBloom) return { kind: "bloom", bytes: SketchIO.writeBloom(lastBloom) };
    return null;
  };

  const downloadBlob = (blob: Blob, filename: string) => {
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = filename;
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleExportPsk1 = () => {
    setIoError(null);
    const current = buildCurrentPsk1();
    if (!current) {
      setIoError("Run a PSK1-supported sketch (CMS, HLL, t-digest, or Bloom) before exporting.");
      return;
    }
    downloadBlob(
      new Blob([new Uint8Array(current.bytes)], { type: "application/octet-stream" }),
      `${current.kind}.psk1`,
    );
    setIoMessage(`Exported ${current.kind}.psk1 (${current.bytes.byteLength} B).`);
  };

  const handleExportJson = () => {
    setIoError(null);
    const current = buildCurrentPsk1();
    if (!current) {
      setIoError("Run a PSK1-supported sketch (CMS, HLL, t-digest, or Bloom) before exporting.");
      return;
    }
    const payload: JsonSketchExport = {
      format: "probabilistic-sketches-json",
      version: 1,
      type: current.kind,
      summary: {
        sketchType,
        totalIngested,
        distinctCount,
        measuredError,
        predictedError,
        sketchBytes: sketchBytes.toString(),
      },
      psk1Base64: encodeBase64(current.bytes),
    };
    downloadBlob(
      new Blob([JSON.stringify(payload, null, 2)], { type: "application/json" }),
      `${current.kind}.json`,
    );
    setIoMessage(`Exported ${current.kind}.json.`);
  };

  const handleImportFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    setRunError(null);
    setIoError(null);
    setIoMessage(null);
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    if (file.size > MAX_SNAPSHOT_BYTES) {
      setIoError(
        `File exceeds maximum snapshot size (${Math.round(MAX_SNAPSHOT_BYTES / (1024 * 1024))} MB).`,
      );
      return;
    }
    if (!Number.isSafeInteger(streamSeed)) {
      setIoError("Seed must be a safe integer before importing.");
      return;
    }
    try {
      let bytes: Uint8Array;
      if (file.name.toLowerCase().endsWith(".json")) {
        const parsed = JSON.parse(await file.text()) as Partial<JsonSketchExport>;
        if (parsed.format !== "probabilistic-sketches-json" || typeof parsed.psk1Base64 !== "string") {
          throw new Error("Invalid JSON sketch export format.");
        }
        bytes = decodeBase64(parsed.psk1Base64);
      } else {
        bytes = new Uint8Array(await file.arrayBuffer());
      }
      const kind = detectPsk1Kind(bytes);
      const hasher = new Murmur3_128(BigInt(streamSeed));

      if (kind === "cms") {
        const imported = SketchIO.readCms(bytes, hasher);
        clearResults();
        setSketchType("cms");
        setSketch(imported);
        setSketchBytes(imported.sizeInBytes());
        setIoMessage(`Imported CMS (${imported.width()}×${imported.depth()}) from ${file.name}.`);
      } else if (kind === "hll") {
        const imported = SketchIO.readHll(bytes, hasher);
        const est = imported.estimateCardinality();
        clearResults();
        setSketchType("hll");
        setHllPrecision(imported.precision());
        setLastHll(imported);
        setHllEstimate(est);
        setHllSparse(false);
        setSketchBytes(imported.sizeInBytes());
        setIoMessage(`Imported HLL (p=${imported.precision()}, est≈${Math.round(est).toLocaleString()}) from ${file.name}.`);
      } else if (kind === "tdigest") {
        const imported = SketchIO.readTDigest(bytes);
        clearResults();
        setSketchType("tdigest");
        setLastDigest(imported);
        setTdCentroidCount(imported.centroidCount());
        setTdCentroids(
          imported.centroids().map((c) => ({
            mean: c.mean.toFixed(1),
            weight: Number(c.weight.toFixed(1)),
          })),
        );
        setSketchBytes(imported.sizeInBytes());
        setIoMessage(`Imported t-digest (δ=${imported.compression()}, ${imported.centroidCount()} centroids) from ${file.name}.`);
      } else {
        const imported = SketchIO.readBloom(bytes, hasher);
        const words = imported.copyWords();
        let setBits = 0;
        for (let i = 0; i < words.length; i++) setBits += countSetBits64(words[i]);
        const totalBits = Number(imported.bitCount());
        const unsetBits = Math.max(0, totalBits - setBits);
        const fillPct = totalBits > 0 ? (setBits / totalBits) * 100 : 0;
        clearResults();
        setSketchType("bloom");
        setLastBloom(imported);
        setFilterSpecs([
          { label: "Bit fill ratio", value: `${fillPct.toFixed(1)}%`, note: `${setBits.toLocaleString()} / ${totalBits.toLocaleString()} set` },
          { label: "Hash functions", value: `k = ${imported.hashCount()}`, note: "Imported snapshot" },
          { label: "Format", value: "PSK1 v1", note: file.name },
          { label: "Memory", value: formatBytes(imported.sizeInBytes()), note: "Exact loaded size" },
        ]);
        setFilterChart({
          title: "Bit-array density (1s vs 0s)",
          subtitle: `Loaded snapshot with ${totalBits.toLocaleString()} bits`,
          data: [
            { label: "Set (1)", count: setBits, note: `${fillPct.toFixed(1)}% of bit array`, highlight: true },
            { label: "Unset (0)", count: unsetBits, note: `${(100 - fillPct).toFixed(1)}% remaining` },
          ],
        });
        setSketchBytes(imported.sizeInBytes());
        setIoMessage(`Imported BloomFilter (${imported.bitCount().toLocaleString()} bits, k=${imported.hashCount()}) from ${file.name}.`);
      }
    } catch (err) {
      setIoError(err instanceof Error ? err.message : "Failed to import sketch file.");
    }
  };

  const memoryRatio =
    sketchBytes > BigInt(0) && exactBytes > BigInt(0)
      ? Number(exactBytes) / Number(sketchBytes)
      : 0;
  const activeSketchMeta = sketches.find((s) => s.value === sketchType)!;

  return (
    <div className="flex min-h-screen flex-col bg-background text-foreground">
      {/* Header */}
      <header className="sticky top-0 z-20 flex h-14 items-center justify-between gap-4 border-b border-border bg-background/90 px-4 backdrop-blur sm:px-6">
        <div className="flex min-w-0 items-center gap-3">
          <BrandMark />
          <div className="min-w-0">
            <h1 className="truncate text-sm font-semibold tracking-tight text-foreground">
              Probabilistic Sketches
            </h1>
            <p className="hidden truncate font-mono text-[11px] text-muted-foreground sm:block">
              bit-exact TypeScript port · Java 25 golden vectors
            </p>
          </div>
        </div>

        <div className="flex items-center gap-1.5 sm:gap-2">
          <input
            ref={fileInputRef}
            type="file"
            accept=".psk1,.json,.bin"
            className="hidden"
            onChange={handleImportFile}
          />
          <Button
            variant="outline"
            size="sm"
            aria-label="Import snapshot"
            onClick={() => fileInputRef.current?.click()}
          >
            <Upload className="mr-1.5 h-3.5 w-3.5" />
            <span className="sr-only sm:not-sr-only">Import</span>
          </Button>
          <Button variant="outline" size="sm" disabled={!canExportPsk1} onClick={handleExportJson}>
            <Download className="mr-1.5 h-3.5 w-3.5" />
            JSON
          </Button>
          <Button variant="outline" size="sm" disabled={!canExportPsk1} onClick={handleExportPsk1}>
            <Download className="mr-1.5 h-3.5 w-3.5" />
            PSK1
          </Button>
          <ThemeToggle />
        </div>
      </header>

      {(runError || ioError || ioMessage) && (
        <div
          role={runError || ioError ? "alert" : "status"}
          className={`border-b border-border px-4 py-2 font-mono text-xs sm:px-6 ${
            runError || ioError
              ? "bg-destructive/10 text-destructive"
              : "bg-primary/10 text-primary"
          }`}
        >
          {runError ?? ioError ?? ioMessage}
        </div>
      )}

      {/* Main shell */}
      <div className="grid w-full flex-1 grid-cols-1 lg:grid-cols-[276px_minmax(0,1fr)]">
        {/* Control rail */}
        <aside className="border-b border-border bg-card/50 p-4 lg:sticky lg:top-14 lg:h-[calc(100vh-3.5rem)] lg:overflow-y-auto lg:border-b-0 lg:border-r">
          <div className="space-y-5">
            {/* Sketch selector */}
            <section className="space-y-2">
              <div className="flex items-center justify-between">
                <Label htmlFor="sketch-select" className="text-xs font-medium text-foreground">
                  Sketch
                </Label>
                <span className="font-mono text-[11px] text-muted-foreground">
                  {activeSketchMeta.family}
                </span>
              </div>
              <Select
                value={sketchType}
                onValueChange={(v) => {
                  const next = v as SketchValue;
                  if (next === sketchType) return;
                  setSketchType(next);
                  clearResults();
                  setRunError(null);
                  setIoError(null);
                  setIoMessage(null);
                }}
              >
                <SelectTrigger id="sketch-select" className="w-full bg-background">
                  <SelectValue placeholder="Select a sketch" />
                </SelectTrigger>
                <SelectContent>
                  {sketches.map((s) => (
                    <SelectItem key={s.value} value={s.value}>
                      {s.label}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
            </section>

            <div className="h-px bg-border" />

            {/* Parameters */}
            <section className="space-y-4">
              <h2 className="text-xs font-medium text-foreground">Parameters</h2>

              {isFilter ? (
                <>
                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <Label className="text-xs text-muted-foreground">Target FP rate</Label>
                      <span className="font-mono text-xs tabular-nums text-foreground">
                        {(fpRate * 100).toFixed(1)}%
                      </span>
                    </div>
                    <Slider
                      value={fpRate}
                      onValueChange={(v) => setFpRate(Array.isArray(v) ? v[0] : v)}
                      min={0.001}
                      max={0.1}
                      step={0.001}
                    />
                    <p className="font-mono text-[11px] text-muted-foreground">
                      lower FP requires more bits
                    </p>
                  </div>

                  {sketchType === "cuckoo" && (
                    <div className="space-y-2">
                      <Label htmlFor="cuckoo-bucket-size" className="text-xs text-muted-foreground">
                        Bucket size
                      </Label>
                      <Select
                        value={cuckooBucketSize}
                        onValueChange={(v) => setCuckooBucketSize(v as BucketChoice)}
                      >
                        <SelectTrigger id="cuckoo-bucket-size" className="w-full bg-background">
                          <SelectValue placeholder="Bucket size" />
                        </SelectTrigger>
                        <SelectContent>
                          <SelectItem value="2">2 slots / bucket</SelectItem>
                          <SelectItem value="4">4 slots / bucket</SelectItem>
                          <SelectItem value="8">8 slots / bucket</SelectItem>
                        </SelectContent>
                      </Select>
                    </div>
                  )}
                </>
              ) : isTdigest ? (
                <>
                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <Label className="text-xs text-muted-foreground">Compression (δ)</Label>
                      <span className="font-mono text-xs tabular-nums text-foreground">
                        {tdCompression}
                      </span>
                    </div>
                    <Slider
                      value={tdCompression}
                      onValueChange={(v) => setTdCompression(Array.isArray(v) ? v[0] : v)}
                      min={20}
                      max={500}
                      step={10}
                    />
                    <p className="font-mono text-[11px] text-muted-foreground">
                      higher δ sharpens tail quantiles
                    </p>
                  </div>

                  <div className="space-y-2">
                    <Label htmlFor="td-scale" className="text-xs text-muted-foreground">
                      Scale function
                    </Label>
                    <Select value={tdScale} onValueChange={(v) => setTdScale(v as ScaleChoice)}>
                      <SelectTrigger id="td-scale" className="w-full bg-background">
                        <SelectValue placeholder="Select scale" />
                      </SelectTrigger>
                      <SelectContent>
                        <SelectItem value="K0">K0 · linear</SelectItem>
                        <SelectItem value="K1">K1 · arcsin (default)</SelectItem>
                        <SelectItem value="K2">K2 · log-odds</SelectItem>
                      </SelectContent>
                    </Select>
                  </div>
                </>
              ) : isHll ? (
                <>
                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <Label className="text-xs text-muted-foreground">Precision (p)</Label>
                      <span className="font-mono text-xs tabular-nums text-foreground">
                        p = {hllPrecision}
                      </span>
                    </div>
                    <Slider
                      value={hllPrecision}
                      onValueChange={(v) => setHllPrecision(Array.isArray(v) ? v[0] : v)}
                      min={4}
                      max={18}
                      step={1}
                    />
                    <p className="font-mono text-[11px] tabular-nums text-muted-foreground">
                      m = {hllM.toLocaleString()} · σ ≈ 1.04/√m = {(hllStdErr * 100).toFixed(2)}%
                    </p>
                  </div>

                  <div className="space-y-2">
                    <Label htmlFor="hll-backend" className="text-xs text-muted-foreground">
                      Backend
                    </Label>
                    <Select
                      value={sketchType === "hll" && hllBackend === "SPARSE" ? "PACKED" : hllBackend}
                      onValueChange={(v) => setHllBackend(v as HllBackendChoice)}
                    >
                      <SelectTrigger id="hll-backend" className="w-full bg-background">
                        <SelectValue placeholder="Select backend" />
                      </SelectTrigger>
                      <SelectContent>
                        <SelectItem value="BYTE">BYTE (1 byte / reg)</SelectItem>
                        <SelectItem value="PACKED">PACKED (6 bits / reg)</SelectItem>
                        {sketchType === "hllpp" && (
                          <SelectItem value="SPARSE">SPARSE → PACKED</SelectItem>
                        )}
                      </SelectContent>
                    </Select>
                  </div>
                </>
              ) : (
                <>
                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <Label className="text-xs text-muted-foreground">Error tolerance (ε)</Label>
                      <span className="font-mono text-xs tabular-nums text-foreground">
                        {epsilon.toFixed(3)}
                      </span>
                    </div>
                    <Slider
                      value={epsilon}
                      onValueChange={(v) => setEpsilon(Array.isArray(v) ? v[0] : v)}
                      min={0.001}
                      max={0.5}
                      step={0.001}
                    />
                    <p className="font-mono text-[11px] tabular-nums text-muted-foreground">
                      w = ⌈e/ε⌉ pow2 → {dims.width.toLocaleString()} cols
                    </p>
                  </div>

                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <Label className="text-xs text-muted-foreground">Failure prob (δ)</Label>
                      <span className="font-mono text-xs tabular-nums text-foreground">
                        {delta.toFixed(3)}
                      </span>
                    </div>
                    <Slider
                      value={delta}
                      onValueChange={(v) => setDelta(Array.isArray(v) ? v[0] : v)}
                      min={0.001}
                      max={0.5}
                      step={0.001}
                    />
                    <p className="font-mono text-[11px] tabular-nums text-muted-foreground">
                      d = ⌈ln(1/δ)⌉ → {dims.depth} rows
                    </p>
                  </div>

                  <div className="space-y-2">
                    <div className="flex items-center justify-between">
                      <Label className="text-xs text-muted-foreground">Top-K heavy hitters</Label>
                      <span className="font-mono text-xs tabular-nums text-foreground">{topK}</span>
                    </div>
                    <Slider
                      value={topK}
                      onValueChange={(v) => setTopK(Array.isArray(v) ? v[0] : v)}
                      min={0}
                      max={50}
                      step={1}
                    />
                    <p className="font-mono text-[11px] text-muted-foreground">
                      min-heap tracked keys
                    </p>
                  </div>
                </>
              )}
            </section>

            <div className="h-px bg-border" />

            {/* Stream */}
            <section className="space-y-3">
              <h2 className="text-xs font-medium text-foreground">Stream</h2>

              <div className="space-y-1.5">
                <Label htmlFor="stream-source" className="text-xs text-muted-foreground">
                  Distribution
                </Label>
                <Select value={streamType} onValueChange={(v) => setStreamType(v as StreamSourceType)}>
                  <SelectTrigger id="stream-source" className="w-full bg-background">
                    <SelectValue placeholder="Select source" />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem value="uniform">Uniform</SelectItem>
                    <SelectItem value="zipfian">Zipfian (skew = 1.0)</SelectItem>
                    <SelectItem value="sequential">Sequential</SelectItem>
                  </SelectContent>
                </Select>
              </div>

              <div className="grid grid-cols-2 gap-2.5">
                <div className="space-y-1.5">
                  <Label htmlFor="stream-count" className="text-xs text-muted-foreground">
                    Items (N)
                  </Label>
                  <Input
                    id="stream-count"
                    type="number"
                    min={0}
                    max={MAX_ITEMS}
                    step={1}
                    className="bg-background font-mono text-xs tabular-nums"
                    value={streamCount}
                    onChange={(e) => setStreamCount(Number(e.target.value))}
                  />
                </div>

                <div className="space-y-1.5">
                  <Label htmlFor="stream-seed" className="text-xs text-muted-foreground">
                    Seed
                  </Label>
                  <Input
                    id="stream-seed"
                    type="number"
                    step={1}
                    className="bg-background font-mono text-xs tabular-nums"
                    value={streamSeed}
                    onChange={(e) => setStreamSeed(Number(e.target.value))}
                  />
                </div>
              </div>

              <Button onClick={handleRun} className="mt-2 w-full">
                <Play className="mr-2 h-3.5 w-3.5" />
                Run sketch
              </Button>
            </section>
          </div>
        </aside>

        {/* Results pane */}
        <main className="space-y-6 p-4 sm:p-6">
          {/* KPI Row */}
          <section className="grid grid-cols-1 gap-4 sm:grid-cols-3">
            <StatCard
              label="Items ingested"
              value={totalIngested.toLocaleString()}
              detail={
                runMeta
                  ? isFilter
                    ? `unique generated keys · seed ${runMeta.streamSeed}`
                    : `${runMeta.streamType} stream · seed ${runMeta.streamSeed}`
                  : "No run yet"
              }
            />
            <StatCard
              label={isTdigest ? "Centroids" : isFilter ? "Inserted keys" : "Distinct keys"}
              value={
                isTdigest
                  ? tdCentroidCount.toLocaleString()
                  : distinctCount.toLocaleString()
              }
              detail={
                memoryRatio > 0
                  ? `${formatBytes(sketchBytes)} (${formatSpaceRatio(memoryRatio)})`
                  : formatBytes(sketchBytes)
              }
            />
            <StatCard
              label={
                isFilter
                  ? "False-positive rate"
                  : isTdigest
                    ? "Max rank error"
                    : isHll
                      ? "Relative error"
                      : "Max over-count"
              }
              value={
                isFilter || isTdigest || isHll
                  ? `${measuredError.toFixed(isTdigest || isFilter ? 3 : 2)}%`
                  : measuredError.toLocaleString()
              }
              detail={
                !runMeta
                  ? "No run yet"
                  : isFilter
                    ? `target ${predictedError.toFixed(3)}% · 2,000 probes`
                    : isTdigest
                      ? `worst across p1–p99.9`
                      : isHll
                        ? `est ${Math.round(hllEstimate).toLocaleString()} · σ ${predictedError.toFixed(2)}%${sketchType === "hllpp" ? ` · ${hllSparse ? "sparse" : "dense"}` : ""}`
                        : `bound ε·N = ${formatBound(predictedError)} · ${measuredError <= predictedError ? "within bound" : "above bound"}`
              }
              tone={
                !runMeta
                  ? "default"
                  : !isTdigest && predictedError > 0 && measuredError <= predictedError
                    ? "bound"
                    : "accent"
              }
            />
          </section>

          {/* Charts Row: 2/3 primary + 1/3 memory */}
          <section className="grid grid-cols-1 gap-4 xl:grid-cols-3">
            {/* Primary chart */}
            <div className="rounded-xl border border-border bg-card p-5 xl:col-span-2">
              <div className="mb-4 flex flex-wrap items-start justify-between gap-2">
                <div>
                  <h2 className="text-sm font-medium text-foreground">
                    {isFilter
                      ? "False-positive rate vs target"
                      : isTdigest
                        ? "Quantile rank-interval error"
                        : isHll
                          ? "Cardinality error over stream"
                          : "Max over-count vs ε·N bound"}
                  </h2>
                  <p className="mt-0.5 text-xs text-muted-foreground">
                    {isFilter
                      ? "Empirical negative-probe FP% against configured target rate"
                      : isTdigest
                        ? "Distance outside the exact QuantileOracle tie-aware rank interval"
                        : isHll
                          ? "Absolute relative error tracked against the 1.04/√m standard error"
                          : "Bucketed peak over-count across all distinct keys against ε·N"}
                  </p>
                </div>
                <div className="flex items-center gap-3 font-mono text-[11px] text-muted-foreground">
                  <span className="flex items-center gap-1.5">
                    <span className="h-2 w-2 rounded-full bg-primary" />
                    Measured
                  </span>
                  {!isTdigest && !isFilter && (
                    <span className="flex items-center gap-1.5">
                      <span className="h-0.5 w-3 border-t-2 border-dashed border-bound" />
                      Bound
                    </span>
                  )}
                </div>
              </div>

              <div className="h-72 w-full">
                <ResponsiveContainer width="100%" height="100%">
                  {isFilter ? (
                    <BarChart
                      data={
                        filterSeries.length > 0
                          ? filterSeries
                          : [
                              { metric: "Empirical FP", pct: 0 },
                              { metric: "Target FP", pct: Number((fpRate * 100).toFixed(3)) },
                            ]
                      }
                      barCategoryGap="36%"
                    >
                      <CartesianGrid strokeDasharray="3 3" vertical={false} />
                      <XAxis dataKey="metric" tickLine={false} axisLine={false} />
                      <YAxis
                        tickLine={false}
                        axisLine={false}
                        tickFormatter={(v) => `${v}%`}
                        width={46}
                      />
                      <Tooltip
                        cursor={{ fill: "var(--muted)", opacity: 0.6 }}
                        content={
                          <SketchTooltip
                            valueFormatter={(v) => `${Number(v).toFixed(3)}%`}
                            nameFormatter={() => "FP rate"}
                            note={() =>
                              `Target is ${((runMeta?.fpRate ?? fpRate) * 100).toFixed(2)}% over 2,000 negative probes`
                            }
                          />
                        }
                      />
                      <Bar dataKey="pct" radius={[6, 6, 0, 0]}>
                        <Cell fill="var(--primary)" />
                        <Cell fill="var(--bound)" />
                      </Bar>
                    </BarChart>
                  ) : isTdigest ? (
                    <BarChart data={tdSeries.length > 0 ? tdSeries : [{ q: "p50", rankErrPct: 0 }]}>
                      <CartesianGrid strokeDasharray="3 3" vertical={false} />
                      <XAxis dataKey="q" tickLine={false} axisLine={false} />
                      <YAxis
                        tickLine={false}
                        axisLine={false}
                        tickFormatter={(v) => `${v}%`}
                        width={50}
                      />
                      <Tooltip
                        cursor={{ fill: "var(--muted)", opacity: 0.6 }}
                        content={
                          <SketchTooltip
                            labelPrefix="Quantile"
                            valueFormatter={(v) => `${Number(v).toFixed(3)}%`}
                            nameFormatter={() => "Rank error"}
                            note={() =>
                              `Scale ${runMeta?.tdScale ?? tdScale} · δ = ${runMeta?.tdCompression ?? tdCompression}`
                            }
                          />
                        }
                      />
                      <Bar dataKey="rankErrPct" fill="var(--primary)" radius={[4, 4, 0, 0]} />
                    </BarChart>
                  ) : isHll ? (
                    <AreaChart
                      data={
                        hllSeries.length > 0
                          ? hllSeries
                          : [
                              {
                                step: "0",
                                relErrorPct: 0,
                                boundPct: Number((hllStdErr * 100).toFixed(2)),
                              },
                            ]
                      }
                    >
                      <defs>
                        <linearGradient id="hllErrorFill" x1="0" y1="0" x2="0" y2="1">
                          <stop offset="0%" stopColor="var(--primary)" stopOpacity={0.2} />
                          <stop offset="100%" stopColor="var(--primary)" stopOpacity={0} />
                        </linearGradient>
                      </defs>
                      <CartesianGrid strokeDasharray="3 3" vertical={false} />
                      <XAxis dataKey="step" tickLine={false} axisLine={false} />
                      <YAxis
                        tickLine={false}
                        axisLine={false}
                        tickFormatter={(v) => `${v}%`}
                        width={46}
                      />
                      <Tooltip
                        cursor={{ stroke: "var(--border)", strokeDasharray: "3 3" }}
                        content={
                          <SketchTooltip
                            labelPrefix="Step"
                            valueFormatter={(v) => `${Number(v).toFixed(2)}%`}
                            nameFormatter={(e) =>
                              e.dataKey === "boundPct" ? "1.04/√m bound" : "Rel error"
                            }
                            note={(payload) => {
                              const err = Number(payload.find((p) => p.dataKey === "relErrorPct")?.value ?? 0);
                              const b = Number(payload.find((p) => p.dataKey === "boundPct")?.value ?? 0);
                              return err <= b
                                ? `Within 1σ bound (${(b - err).toFixed(2)}% margin)`
                                : `${(err - b).toFixed(2)}% above 1σ (expected ~32% of trials)`;
                            }}
                          />
                        }
                      />
                      <Area
                        type="monotone"
                        dataKey="relErrorPct"
                        stroke="var(--primary)"
                        strokeWidth={2}
                        fill="url(#hllErrorFill)"
                        activeDot={{ r: 4, fill: "var(--primary)", stroke: "var(--card)", strokeWidth: 2 }}
                      />
                      <Line
                        type="monotone"
                        dataKey="boundPct"
                        stroke="var(--bound)"
                        strokeWidth={1.75}
                        strokeDasharray="5 4"
                        dot={false}
                      />
                    </AreaChart>
                  ) : (
                    <AreaChart
                      data={
                        cmsSeries.length > 0
                          ? cmsSeries
                          : [{ bucket: "B1", overCount: 0, bound: predictedError }]
                      }
                    >
                      <defs>
                        <linearGradient id="cmsErrorFill" x1="0" y1="0" x2="0" y2="1">
                          <stop offset="0%" stopColor="var(--primary)" stopOpacity={0.2} />
                          <stop offset="100%" stopColor="var(--primary)" stopOpacity={0} />
                        </linearGradient>
                      </defs>
                      <CartesianGrid strokeDasharray="3 3" vertical={false} />
                      <XAxis dataKey="bucket" tickLine={false} axisLine={false} />
                      <YAxis tickLine={false} axisLine={false} width={44} />
                      <Tooltip
                        cursor={{ stroke: "var(--border)", strokeDasharray: "3 3" }}
                        content={
                          <SketchTooltip
                            labelPrefix="Key bucket"
                            valueFormatter={(v) => `${Number(v).toLocaleString()} counts`}
                            nameFormatter={(e) =>
                              e.dataKey === "bound" ? "ε·N bound" : "Max over-count"
                            }
                            note={(payload) => {
                              if (!runMeta) return null;
                              const over = Number(payload.find((p) => p.dataKey === "overCount")?.value ?? 0);
                              const b = Number(payload.find((p) => p.dataKey === "bound")?.value ?? 0);
                              return over <= b
                                ? `Within ε·N bound (margin: ${formatBound(b - over)})`
                                : `Exceeded ε·N by ${formatBound(over - b)} (prob ≤ δ)`;
                            }}
                          />
                        }
                      />
                      <Area
                        type="monotone"
                        dataKey="overCount"
                        stroke="var(--primary)"
                        strokeWidth={2}
                        fill="url(#cmsErrorFill)"
                        activeDot={{ r: 4, fill: "var(--primary)", stroke: "var(--card)", strokeWidth: 2 }}
                      />
                      <Line
                        type="monotone"
                        dataKey="bound"
                        stroke="var(--bound)"
                        strokeWidth={1.75}
                        strokeDasharray="5 4"
                        dot={false}
                      />
                    </AreaChart>
                  )}
                </ResponsiveContainer>
              </div>
            </div>

            {/* Memory card */}
            <div className="rounded-xl border border-border bg-card p-5">
              <div className="mb-4">
                <h2 className="text-sm font-medium text-foreground">Memory vs exact baseline</h2>
                <p className="mt-0.5 text-xs text-muted-foreground">
                  {isTdigest
                    ? "Digest workspace vs exact Float64Array oracle"
                    : isHll
                      ? "Register storage vs 8 B/distinct key set"
                      : "Sketch footprint vs 16 B/distinct modeled map"}
                </p>
              </div>
              <div className="h-72 w-full">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart
                    data={[
                      { name: "Sketch", bytes: Number(sketchBytes) },
                      { name: "Exact", bytes: Number(exactBytes) },
                    ]}
                    barCategoryGap="34%"
                  >
                    <CartesianGrid strokeDasharray="3 3" vertical={false} />
                    <XAxis dataKey="name" tickLine={false} axisLine={false} />
                    <YAxis
                      tickLine={false}
                      axisLine={false}
                      width={52}
                      tickFormatter={(v) => formatBytes(Number(v))}
                    />
                    <Tooltip
                      cursor={{ fill: "var(--muted)", opacity: 0.6 }}
                      content={
                        <SketchTooltip
                          valueFormatter={(v) => formatBytes(Number(v))}
                          nameFormatter={() => "Footprint"}
                          note={() =>
                            memoryRatio > 0
                              ? `${formatSpaceRatio(memoryRatio)} than modeled exact baseline`
                              : null
                          }
                        />
                      }
                    />
                    <Bar dataKey="bytes" radius={[6, 6, 0, 0]}>
                      <Cell fill="var(--primary)" />
                      <Cell fill="var(--muted-foreground)" fillOpacity={0.45} />
                    </Bar>
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>
          </section>

          {/* Internals */}
          <section className="rounded-xl border border-border bg-card p-5">
            <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
              <div>
                <h2 className="text-sm font-medium text-foreground">Sketch internals</h2>
                <p className="mt-0.5 text-xs text-muted-foreground">
                  {isFilter
                    ? "Exact filter geometry, hash parameters, and empirical space ratio"
                    : isTdigest
                      ? "Centroid weight profile across sorted cluster means"
                      : isHll
                        ? "Non-zero register rank (ρ) histogram across m = 2^p registers"
                        : "Counter cell heatmap preview and Top-K heavy hitters"}
                </p>
              </div>
              {sketch && (
                <span className="font-mono text-[11px] tabular-nums text-muted-foreground">
                  {inspect ? `${inspect.rows}×${inspect.cols} of ${inspect.depth}×${inspect.width}` : ""}
                </span>
              )}
            </div>

            {isFilter ? (
              filterSpecs.length > 0 ? (
                <div className="space-y-4">
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
                    {filterSpecs.map((spec) => (
                      <div
                        key={spec.label}
                        className="rounded-lg border border-border bg-background/60 px-4 py-3"
                      >
                        <p className="text-xs text-muted-foreground">{spec.label}</p>
                        <p className="mt-1 font-mono text-base font-medium tabular-nums text-foreground">
                          {spec.value}
                        </p>
                        <p className="mt-0.5 font-mono text-[11px] text-muted-foreground">
                          {spec.note}
                        </p>
                      </div>
                    ))}
                  </div>
                  {filterChart && (
                    <div className="rounded-lg border border-border bg-background/40 p-4">
                      <div className="mb-3">
                        <h3 className="text-xs font-medium text-foreground">{filterChart.title}</h3>
                        <p className="mt-0.5 text-[11px] text-muted-foreground">
                          {filterChart.subtitle}
                        </p>
                      </div>
                      <div className="h-56 w-full">
                        <ResponsiveContainer width="100%" height="100%">
                          <BarChart
                            data={filterChart.data}
                            barCategoryGap={filterChart.data.length <= 2 ? "38%" : "22%"}
                            margin={{ top: 8, right: 8, left: 0, bottom: 0 }}
                          >
                            <CartesianGrid strokeDasharray="3 3" vertical={false} />
                            <XAxis dataKey="label" tickLine={false} axisLine={false} />
                            <YAxis tickLine={false} axisLine={false} width={54} />
                            <Tooltip
                              cursor={{ fill: "var(--muted)", opacity: 0.6 }}
                              content={
                                <SketchTooltip
                                  valueFormatter={(v) => Number(v).toLocaleString()}
                                  nameFormatter={() => "Count"}
                                  note={(_, label) =>
                                    filterChart.data.find((d) => d.label === String(label))?.note ??
                                    null
                                  }
                                />
                              }
                            />
                            <Bar dataKey="count" radius={[5, 5, 0, 0]}>
                              {filterChart.data.map((entry) => (
                                <Cell
                                  key={entry.label}
                                  fill={entry.highlight ? "var(--primary)" : "var(--muted-foreground)"}
                                  fillOpacity={entry.highlight ? 1 : 0.45}
                                />
                              ))}
                            </Bar>
                          </BarChart>
                        </ResponsiveContainer>
                      </div>
                    </div>
                  )}
                </div>
              ) : (
                <p className="text-sm text-muted-foreground">
                  Run the filter to inspect its geometry and parameters.
                </p>
              )
            ) : isTdigest ? (
              tdCentroids.length > 0 ? (
                <div className="h-80 w-full">
                  <ResponsiveContainer width="100%" height="100%">
                    <BarChart data={tdCentroids} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
                      <CartesianGrid strokeDasharray="3 3" vertical={false} />
                      <XAxis dataKey="mean" tickLine={false} axisLine={false} />
                      <YAxis tickLine={false} axisLine={false} width={44} />
                      <Tooltip
                        cursor={{ fill: "var(--muted)", opacity: 0.6 }}
                        content={
                          <SketchTooltip
                            labelPrefix="Mean"
                            valueFormatter={(v) => `${Number(v).toLocaleString()} weight`}
                            nameFormatter={() => "Cluster weight"}
                          />
                        }
                      />
                      <Bar dataKey="weight" fill="var(--primary)" radius={[3, 3, 0, 0]} />
                    </BarChart>
                  </ResponsiveContainer>
                </div>
              ) : (
                <p className="text-sm text-muted-foreground">
                  Run the sketch to inspect centroids.
                </p>
              )
            ) : isHll ? (
              hllHist.length > 0 ? (
                <div className="h-80 w-full">
                  <ResponsiveContainer width="100%" height="100%">
                    <BarChart data={hllHist} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
                      <CartesianGrid strokeDasharray="3 3" vertical={false} />
                      <XAxis dataKey="rho" tickLine={false} axisLine={false} />
                      <YAxis tickLine={false} axisLine={false} width={44} />
                      <Tooltip
                        cursor={{ fill: "var(--muted)", opacity: 0.6 }}
                        content={
                          <SketchTooltip
                            labelPrefix="Rank ρ ="
                            valueFormatter={(v) => `${Number(v).toLocaleString()} regs`}
                            nameFormatter={() => "Count"}
                            note={(_, label) => {
                              const row = hllHist.find((h) => h.rho === String(label));
                              return row
                                ? `${row.sharePct.toFixed(2)}% of ${(runMeta?.hllM ?? hllM).toLocaleString()} total registers`
                                : null;
                            }}
                          />
                        }
                      />
                      <Bar dataKey="count" fill="var(--primary)" radius={[4, 4, 0, 0]} />
                    </BarChart>
                  </ResponsiveContainer>
                </div>
              ) : (
                <p className="text-sm text-muted-foreground">
                  Run the sketch to inspect registers.
                </p>
              )
            ) : inspect ? (
              <div className="grid grid-cols-1 items-stretch gap-6 lg:grid-cols-[minmax(0,1fr)_320px]">
                {/* Heatmap */}
                <div className="flex flex-col space-y-3">
                  <div className="flex-1">
                    <div
                      className="grid h-full w-full gap-1.5 rounded-lg border border-border bg-muted/60 p-2.5"
                      style={{
                        gridTemplateColumns: `repeat(${inspect.cols}, minmax(0, 1fr))`,
                        gridTemplateRows: `repeat(${inspect.rows}, minmax(28px, 1fr))`,
                      }}
                    >
                      {inspect.cells.map(({ row, col, value }) => {
                        const ratio =
                          inspect.max > BigInt(0) ? Number(value) / Number(inspect.max) : 0;
                        const isHovered =
                          hoveredCell?.row === row && hoveredCell?.col === col;
                        return (
                          <button
                            key={`${row}-${col}`}
                            type="button"
                            onMouseEnter={() => setHoveredCell({ row, col, value })}
                            onMouseLeave={() => setHoveredCell(null)}
                            onFocus={() => setHoveredCell({ row, col, value })}
                            onBlur={() => setHoveredCell(null)}
                            className={`h-full min-h-[28px] w-full rounded-[4px] border transition-colors duration-100 ${
                              isHovered
                                ? "border-foreground ring-1 ring-foreground/40"
                                : "border-transparent"
                            } ${value === BigInt(0) ? "bg-muted" : ""}`}
                            style={
                              value > BigInt(0)
                                ? {
                                    backgroundColor: "var(--primary)",
                                    opacity: 0.16 + 0.84 * ratio,
                                  }
                                : undefined
                            }
                            aria-label={`cell[${row}][${col}] = ${value.toString()}`}
                          />
                        );
                      })}
                    </div>
                  </div>
                  <p className="font-mono text-[11px] tabular-nums text-muted-foreground">
                    {hoveredCell
                      ? `cell[${hoveredCell.row}][${hoveredCell.col}] = ${hoveredCell.value.toString()} (${inspect.max > BigInt(0) ? ((Number(hoveredCell.value) / Number(inspect.max)) * 100).toFixed(1) : "0.0"}% of max)`
                      : `Hover any cell to inspect exact counter value · peak in slice: ${inspect.max.toString()}`}
                  </p>
                </div>

                {/* Top-K Heavy Hitters */}
                <div className="rounded-lg border border-border bg-background/60 p-3.5">
                  <div className="mb-2 flex items-center justify-between">
                    <h3 className="text-xs font-medium text-foreground">Top-K heavy hitters</h3>
                    <span className="font-mono text-[11px] text-muted-foreground">
                      k = {runMeta?.topK ?? topK}
                    </span>
                  </div>
                  {heavyHitters.length > 0 ? (
                    <table className="w-full font-mono text-xs">
                      <thead>
                        <tr className="border-b border-border text-left text-[10px] text-muted-foreground">
                          <th className="pb-1.5 font-normal">#</th>
                          <th className="pb-1.5 font-normal">Key (hex)</th>
                          <th className="pb-1.5 text-right font-normal">Est</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-border/60">
                        {heavyHitters.map((row) => (
                          <tr key={row.rank}>
                            <td className="py-1.5 text-muted-foreground tabular-nums">
                              {row.rank}
                            </td>
                            <td className="py-1.5 text-foreground">{row.keyHex}</td>
                            <td className="py-1.5 text-right font-medium tabular-nums text-primary">
                              {row.estimate}
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  ) : (
                    <p className="py-4 text-xs text-muted-foreground">
                      {topK === 0
                        ? "Heavy hitter tracking is off (k = 0)."
                        : "Run the sketch to populate top keys."}
                    </p>
                  )}
                </div>
              </div>
            ) : (
              <p className="text-sm text-muted-foreground">Run the sketch to inspect cells.</p>
            )}
          </section>
        </main>
      </div>
    </div>
  );
}

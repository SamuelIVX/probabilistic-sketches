"use client";

import * as React from "react";
import { Download, Upload } from "lucide-react";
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
import { ControlRail } from "@/components/control-rail";
import { SketchInternals } from "@/components/sketch-internals";
import { SketchTooltip } from "@/components/sketch-tooltip";
import { StatCard } from "@/components/stat-card";
import { ThemeToggle } from "@/components/theme-toggle";
import { Button } from "@/components/ui/button";
import { BloomFilter } from "@/lib/bloom-filter";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { CountMinSketch } from "@/lib/count-min-sketch";
import {
  BucketChoice,
  buildBloomDensity,
  FilterChartState,
  FilterSpecItem,
  formatBound,
  formatBytes,
  formatSpaceRatio,
  HeavyHitterRow,
  HllBackendChoice,
  MAX_ITEMS,
  runCmsSketch,
  runFilterSketch,
  runHllSketch,
  RunMeta,
  runTDigestSketch,
  ScaleChoice,
  SketchValue,
  StreamSourceType,
} from "@/lib/dashboard-runners";
import { HyperLogLog } from "@/lib/hyperloglog";
import { MergingDigest } from "@/lib/merging-digest";
import { Murmur3_128 } from "@/lib/murmur3-128";
import {
  decodeBase64,
  detectPsk1Kind,
  encodeBase64,
  JsonSketchExport,
  MAX_SNAPSHOT_BYTES,
  SketchIO,
  SketchKind,
} from "@/lib/sketch-io";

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
  const [filterChart, setFilterChart] = React.useState<FilterChartState | null>(null);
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
    const meta: RunMeta = { streamType, streamSeed, hllM, fpRate, tdScale, tdCompression, topK };
    const hasher = new Murmur3_128(BigInt(streamSeed));

    if (sketchType === "bloom" || sketchType === "cbf" || sketchType === "cuckoo") {
      if (streamCount === 0) {
        clearResults();
        setRunError("Filters require at least 1 item (N >= 1).");
        return;
      }
      const res = runFilterSketch({
        sketchType,
        inserted: streamCount,
        fpRate,
        cuckooBucketSize,
        streamSeed,
        hasher,
      });
      setSketch(null);
      setLastHll(null);
      setLastDigest(null);
      setLastBloom(res.bloom);
      setFilterSeries(res.filterSeries);
      setFilterSpecs(res.filterSpecs);
      setFilterChart(res.filterChart);
      setRunMeta(meta);
      setMeasuredError(res.measuredError);
      setPredictedError(res.predictedError);
      setDistinctCount(res.distinctCount);
      setTotalIngested(res.totalIngested);
      setSketchBytes(res.sketchBytes);
      setExactBytes(res.exactBytes);
      return;
    }

    if (sketchType === "tdigest") {
      if (streamCount === 0) {
        clearResults();
        setRunError("t-digest requires at least 1 item (N >= 1).");
        return;
      }
      const res = runTDigestSketch({
        compression: tdCompression,
        scale: tdScale,
        streamCount,
        streamType,
        streamSeed,
      });
      setSketch(null);
      setLastHll(null);
      setLastBloom(null);
      setLastDigest(res.digest);
      setTdSeries(res.tdSeries);
      setTdCentroids(res.tdCentroids);
      setTdCentroidCount(res.tdCentroidCount);
      setRunMeta(meta);
      setMeasuredError(res.measuredError);
      setPredictedError(res.predictedError);
      setDistinctCount(res.distinctCount);
      setTotalIngested(res.totalIngested);
      setSketchBytes(res.sketchBytes);
      setExactBytes(res.exactBytes);
      return;
    }

    if (sketchType === "hll" || sketchType === "hllpp") {
      const res = runHllSketch({
        sketchType,
        precision: hllPrecision,
        backend: hllBackend,
        stdErr: hllStdErr,
        streamType,
        streamSeed,
        streamCount,
        hasher,
      });
      setSketch(null);
      setLastDigest(null);
      setLastBloom(null);
      setLastHll(res.hll);
      setHllEstimate(res.hllEstimate);
      setHllSparse(res.hllSparse);
      setHllSeries(res.hllSeries);
      setHllHist(res.hllHist);
      setRunMeta(meta);
      setMeasuredError(res.measuredError);
      setPredictedError(res.predictedError);
      setDistinctCount(res.distinctCount);
      setTotalIngested(res.totalIngested);
      setSketchBytes(res.sketchBytes);
      setExactBytes(res.exactBytes);
      return;
    }

    const res = runCmsSketch({ dims, epsilon, topK, streamType, streamSeed, streamCount, hasher });
    setSketch(res.sketch);
    setLastHll(null);
    setLastDigest(null);
    setLastBloom(null);
    setCmsSeries(res.cmsSeries);
    setHeavyHitters(res.heavyHitters);
    setRunMeta(meta);
    setMeasuredError(res.measuredError);
    setPredictedError(res.predictedError);
    setDistinctCount(res.distinctCount);
    setTotalIngested(res.totalIngested);
    setSketchBytes(res.sketchBytes);
    setExactBytes(res.exactBytes);
  }, [
    cuckooBucketSize,
    dims,
    epsilon,
    fpRate,
    hllBackend,
    hllM,
    hllPrecision,
    hllStdErr,
    sketchType,
    streamCount,
    streamSeed,
    streamType,
    tdCompression,
    tdScale,
    topK,
  ]);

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

  const handleExport = (format: "psk1" | "json") => {
    setIoError(null);
    const current = buildCurrentPsk1();
    if (!current) {
      setIoError("Run a PSK1-supported sketch (CMS, HLL, t-digest, or Bloom) before exporting.");
      return;
    }
    if (format === "psk1") {
      downloadBlob(
        new Blob([new Uint8Array(current.bytes)], { type: "application/octet-stream" }),
        `${current.kind}.psk1`,
      );
      setIoMessage(`Exported ${current.kind}.psk1 (${current.bytes.byteLength} B).`);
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
        const totalBits = Number(imported.bitCount());
        const density = buildBloomDensity(imported, totalBits, `Loaded snapshot with ${totalBits.toLocaleString()} bits`);
        clearResults();
        setSketchType("bloom");
        setLastBloom(imported);
        setFilterSpecs([
          { label: "Bit fill ratio", value: `${density.fillPct.toFixed(1)}%`, note: `${density.setBits.toLocaleString()} / ${totalBits.toLocaleString()} set` },
          { label: "Hash functions", value: `k = ${imported.hashCount()}`, note: "Imported snapshot" },
          { label: "Format", value: "PSK1 v1", note: file.name },
          { label: "Memory", value: formatBytes(imported.sizeInBytes()), note: "Exact loaded size" },
        ]);
        setFilterChart(density.chart);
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

  return (
    <div className="flex min-h-screen flex-col bg-background text-foreground">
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
          <Button variant="outline" size="sm" disabled={!canExportPsk1} onClick={() => handleExport("json")}>
            <Download className="mr-1.5 h-3.5 w-3.5" />
            JSON
          </Button>
          <Button variant="outline" size="sm" disabled={!canExportPsk1} onClick={() => handleExport("psk1")}>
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

      <div className="grid w-full flex-1 grid-cols-1 lg:grid-cols-[276px_minmax(0,1fr)]">
        <ControlRail
          sketchType={sketchType}
          onSketchChange={(next) => {
            if (next === sketchType) return;
            setSketchType(next);
            clearResults();
            setRunError(null);
            setIoError(null);
            setIoMessage(null);
          }}
          epsilon={epsilon}
          setEpsilon={setEpsilon}
          delta={delta}
          setDelta={setDelta}
          topK={topK}
          setTopK={setTopK}
          dims={dims}
          hllPrecision={hllPrecision}
          setHllPrecision={setHllPrecision}
          hllBackend={hllBackend}
          setHllBackend={setHllBackend}
          hllM={hllM}
          hllStdErr={hllStdErr}
          tdCompression={tdCompression}
          setTdCompression={setTdCompression}
          tdScale={tdScale}
          setTdScale={setTdScale}
          fpRate={fpRate}
          setFpRate={setFpRate}
          cuckooBucketSize={cuckooBucketSize}
          setCuckooBucketSize={setCuckooBucketSize}
          streamType={streamType}
          setStreamType={setStreamType}
          streamCount={streamCount}
          setStreamCount={setStreamCount}
          streamSeed={streamSeed}
          setStreamSeed={setStreamSeed}
          onRun={handleRun}
        />

        <main className="space-y-6 p-4 sm:p-6">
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
              value={isTdigest ? tdCentroidCount.toLocaleString() : distinctCount.toLocaleString()}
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
                      ? "worst across p1–p99.9"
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

          <section className="grid grid-cols-1 gap-4 xl:grid-cols-3">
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
                      <YAxis tickLine={false} axisLine={false} tickFormatter={(v) => `${v}%`} width={46} />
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
                      <YAxis tickLine={false} axisLine={false} tickFormatter={(v) => `${v}%`} width={50} />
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
                      <YAxis tickLine={false} axisLine={false} tickFormatter={(v) => `${v}%`} width={46} />
                      <Tooltip
                        cursor={{ stroke: "var(--border)", strokeDasharray: "3 3" }}
                        content={
                          <SketchTooltip
                            labelPrefix="Step"
                            valueFormatter={(v) => `${Number(v).toFixed(2)}%`}
                            nameFormatter={(e) => (e.dataKey === "boundPct" ? "1.04/√m bound" : "Rel error")}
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
                            nameFormatter={(e) => (e.dataKey === "bound" ? "ε·N bound" : "Max over-count")}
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

          <SketchInternals
            isFilter={isFilter}
            isTdigest={isTdigest}
            isHll={isHll}
            filterSpecs={filterSpecs}
            filterChart={filterChart}
            tdCentroids={tdCentroids}
            hllHist={hllHist}
            hllM={hllM}
            inspect={inspect}
            heavyHitters={heavyHitters}
            runMeta={runMeta}
            topK={topK}
            hoveredCell={hoveredCell}
            setHoveredCell={setHoveredCell}
          />
        </main>
      </div>
    </div>
  );
}

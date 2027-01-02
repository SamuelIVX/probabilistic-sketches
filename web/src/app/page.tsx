"use client";

import * as React from "react";
import { Button } from "@/components/ui/button";
import { ThemeToggle } from "@/components/theme-toggle";
import { Select, SelectTrigger, SelectContent, SelectValue, SelectItem } from "@/components/ui/select";
import { Slider } from "@/components/ui/slider";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Separator } from "@/components/ui/separator";
import {
  BarChart,
  Bar,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip,
  ResponsiveContainer,
  LineChart,
  Line,
} from "recharts";
import { Zap, Play } from "lucide-react";
import { CmsBackend, CountMinSketch } from "@/lib/count-min-sketch";
import { CmsDimensions } from "@/lib/cms-dimensions";
import { HllPlusPlus } from "@/lib/hll-plus-plus";
import { HyperLogLog } from "@/lib/hyperloglog";
import { Murmur3_128 } from "@/lib/murmur3-128";
import { SequentialStream, UniformStream, ZipfianStream } from "@/lib/streams";

const sketches = [
  { value: "cms", label: "Count-Min Sketch" },
  { value: "hll", label: "HyperLogLog" },
  { value: "hllpp", label: "HyperLogLog++" },
] as const;

type SketchValue = (typeof sketches)[number]["value"];
type HllBackendChoice = "BYTE" | "PACKED" | "SPARSE";

type StreamSourceType = "uniform" | "zipfian" | "sequential";

export default function Dashboard() {
  const [sketchType, setSketchType] = React.useState<SketchValue>("cms");
  const [epsilon, setEpsilon] = React.useState(0.01);
  const [delta, setDelta] = React.useState(0.01);
  const [topK, setTopK] = React.useState(10);
  const [hllPrecision, setHllPrecision] = React.useState(12);
  const [hllBackend, setHllBackend] = React.useState<HllBackendChoice>("PACKED");
  const [streamCount, setStreamCount] = React.useState(10000);
  const [streamType, setStreamType] = React.useState<StreamSourceType>("uniform");
  const [streamSeed, setStreamSeed] = React.useState(42);

  const isHll = sketchType === "hll" || sketchType === "hllpp";
  const hllM = 1 << hllPrecision;
  const hllStdErr = 1.04 / Math.sqrt(hllM);

  // Derived CMS dimensions
  const dims = React.useMemo(() => {
    try {
      return CmsDimensions.of(epsilon, delta);
    } catch {
      return CmsDimensions.of(0.01, 0.01);
    }
  }, [epsilon, delta]);

  // Sketch instance + exact oracle + stream data
  const [sketch, setSketch] = React.useState<CountMinSketch | null>(null);
  const [hllEstimate, setHllEstimate] = React.useState(0);
  const [hllSparse, setHllSparse] = React.useState(false);
  const [hllSeries, setHllSeries] = React.useState<
    Array<{ step: string; relErrorPct: number; boundPct: number }>
  >([]);
  const [hllHist, setHllHist] = React.useState<Array<{ rho: string; count: number }>>([]);
  const [distinctCount, setDistinctCount] = React.useState(0);
  const [totalIngested, setTotalIngested] = React.useState(0);

  // Results
  const [measuredError, setMeasuredError] = React.useState(0);
  const [predictedError, setPredictedError] = React.useState(0);
  const [sketchBytes, setSketchBytes] = React.useState(BigInt(0));
  const [exactBytes, setExactBytes] = React.useState(BigInt(0));
  const [runError, setRunError] = React.useState<string | null>(null);

  const width = dims.width;
  const depth = dims.depth;

  const inspect = React.useMemo(() => {
    if (!sketch) {
      return null;
    }
    const rows = Math.min(sketch.depth(), 8);
    const cols = Math.min(sketch.width(), 8);
    const cells: Array<{ row: number; col: number; value: bigint }> = [];
    let max = BigInt(0);
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const value = sketch.cellAt(r, c);
        cells.push({ row: r, col: c, value });
        if (value > max) {
          max = value;
        }
      }
    }
    return {
      rows,
      cols,
      cells,
      max,
      depth: sketch.depth(),
      width: sketch.width(),
    };
  }, [sketch]);

  const MAX_ITEMS = 1_000_000;

  const handleRun = () => {
    setRunError(null);
    if (!Number.isSafeInteger(streamSeed)) {
      setRunError("Seed must be a safe integer.");
      return;
    }
    if (!Number.isSafeInteger(streamCount) || streamCount < 0 || streamCount > MAX_ITEMS) {
      setRunError(`Items (N) must be an integer between 0 and ${MAX_ITEMS.toLocaleString()}.`);
      return;
    }

    const hasher = new Murmur3_128(BigInt(streamSeed));

    // Generate stream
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

      const seen = new Set<string>();
      const checkpoints = Math.max(1, Math.floor(streamCount / 10));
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
            step: count.toLocaleString(),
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
        if (r > 0) {
          buckets.set(r, (buckets.get(r) ?? 0) + 1);
        }
      }
      const hist = Array.from(buckets.entries())
        .sort((a, b) => a[0] - b[0])
        .map(([rho, cnt]) => ({ rho: String(rho), count: cnt }));

      setHllEstimate(finalEst);
      setHllSparse(hll instanceof HllPlusPlus && hll.isSparse());
      setHllSeries(series);
      setHllHist(hist);
      setMeasuredError(Number((relErr * 100).toFixed(2)));
      setPredictedError(boundPct);
      setDistinctCount(seen.size);
      setTotalIngested(count);
      setSketchBytes(hll.sizeInBytes());
      setExactBytes(BigInt(seen.size) * BigInt(8));
      return;
    }

    // Build a fresh CMS sketch
    const newSketch = new CountMinSketch(dims, hasher, topK, CmsBackend.LONG);
    setSketch(newSketch);

    const exact = new Map<string, number>();
    let count = 0;
    for (const key of stream) {
      newSketch.add(key);
      const hex = bytesToHex(key);
      exact.set(hex, (exact.get(hex) || 0) + 1);
      count++;
    }

    // Compute exact max over-count across all distinct keys vs theoretical bound epsilon * N
    let maxMeasured = 0;
    for (const [hex, act] of exact.entries()) {
      const est = Number(newSketch.estimateCount(hexToBytes(hex)));
      const over = est - act;
      if (over > maxMeasured) maxMeasured = over;
    }

    const predicted = epsilon * streamCount;
    setSketch(newSketch);
    setMeasuredError(maxMeasured);
    setPredictedError(predicted);
    setDistinctCount(exact.size);
    setTotalIngested(count);
    setSketchBytes(newSketch.sizeInBytes());
    // Modeled baseline: 8-byte key + 8-byte frequency counter per distinct entry
    setExactBytes(BigInt(exact.size) * BigInt(16));
  };

  return (
    <div className="flex flex-col h-screen overflow-hidden bg-background text-foreground">
      {/* Header */}
      <header className="flex items-center justify-between gap-4 px-6 py-3 border-b border-border bg-background/50 backdrop-blur z-10">
        <div className="flex items-center gap-3">
          <div className="flex h-8 w-8 items-center justify-center rounded-lg bg-primary text-primary-foreground">
            <Zap className="h-5 w-5" />
          </div>
          <div>
            <h1 className="text-sm font-semibold tracking-tight">Probabilistic Sketches</h1>
            <p className="text-xs text-muted-foreground">Live sketch parameter exploration</p>
          </div>
        </div>

        <div className="flex items-center gap-2">
          <ThemeToggle />
          <Button variant="outline" size="sm" onClick={handleRun}>
            <Play className="h-4 w-4 mr-2" /> Run sketch
          </Button>
        </div>
      </header>
      {runError && (
        <div
          role="alert"
          className="px-6 py-2 text-xs border-b border-border bg-destructive/10 text-destructive"
        >
          {runError}
        </div>
      )}

      <div className="flex flex-1 overflow-hidden">
        {/* Left: Controls */}
        <aside className="w-80 border-r border-border bg-background flex flex-col overflow-hidden">
          <div className="overflow-y-auto p-4 space-y-6">
            <Card>
              <CardHeader>
                <CardTitle>Sketch</CardTitle>
                <CardDescription>Choose the probabilistic data structure</CardDescription>
              </CardHeader>
              <CardContent>
                <Select
                  value={sketchType}
                  onValueChange={(v) => {
                    const next = v as SketchValue;
                    if (next === sketchType) return;
                    setSketchType(next);
                    setSketch(null);
                    setHllEstimate(0);
                    setHllSparse(false);
                    setHllSeries([]);
                    setHllHist([]);
                    setDistinctCount(0);
                    setTotalIngested(0);
                    setMeasuredError(0);
                    setPredictedError(0);
                    setSketchBytes(BigInt(0));
                    setExactBytes(BigInt(0));
                    setRunError(null);
                  }}
                >
                  <SelectTrigger className="w-full">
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
              </CardContent>
            </Card>

            <Card>
              <CardHeader>
                <CardTitle>Parameters</CardTitle>
                <CardDescription>All tunable parameters for the selected sketch</CardDescription>
              </CardHeader>
              <CardContent className="space-y-4">
                {isHll ? (
                  <>
                    <div className="space-y-2">
                      <Label>Precision (p)</Label>
                      <Slider
                        value={hllPrecision}
                        onValueChange={(v) => setHllPrecision(Array.isArray(v) ? v[0] : v)}
                        min={4}
                        max={18}
                        step={1}
                      />
                      <div className="flex justify-between text-xs text-muted-foreground">
                        <span>{`p = ${hllPrecision} (m = ${hllM.toLocaleString()})`}</span>
                        <span>{`σ ≈ ${(hllStdErr * 100).toFixed(2)}%`}</span>
                      </div>
                    </div>

                    <Separator />

                    <div className="space-y-2">
                      <Label>Backend</Label>
                      <Select
                        value={sketchType === "hll" && hllBackend === "SPARSE" ? "PACKED" : hllBackend}
                        onValueChange={(v) => setHllBackend(v as HllBackendChoice)}
                      >
                        <SelectTrigger className="w-full">
                          <SelectValue placeholder="Select backend" />
                        </SelectTrigger>
                        <SelectContent>
                          <SelectItem value="BYTE">BYTE (1 byte/reg)</SelectItem>
                          <SelectItem value="PACKED">PACKED (6 bits/reg)</SelectItem>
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
                      <Label>ε (error tolerance)</Label>
                      <Slider
                        value={epsilon}
                        onValueChange={(v) => setEpsilon(Array.isArray(v) ? v[0] : v)}
                        min={0.001}
                        max={0.5}
                        step={0.001}
                      />
                      <div className="flex justify-between text-xs text-muted-foreground">
                        <span>{epsilon.toFixed(3)}</span>
                        <span>{`width ≈ ${width}`}</span>
                      </div>
                    </div>

                    <Separator />

                    <div className="space-y-2">
                      <Label>δ (failure probability)</Label>
                      <Slider
                        value={delta}
                        onValueChange={(v) => setDelta(Array.isArray(v) ? v[0] : v)}
                        min={0.001}
                        max={0.5}
                        step={0.001}
                      />
                      <div className="flex justify-between text-xs text-muted-foreground">
                        <span>{delta.toFixed(3)}</span>
                        <span>{`depth ≈ ${depth}`}</span>
                      </div>
                    </div>

                    <Separator />

                    <div className="space-y-2">
                      <Label>Top-K heavy hitters</Label>
                      <Slider
                        value={topK}
                        onValueChange={(v) => setTopK(Array.isArray(v) ? v[0] : v)}
                        min={0}
                        max={50}
                        step={1}
                      />
                      <div className="flex justify-between text-xs text-muted-foreground">
                        <span>{topK}</span>
                        <span>tracked keys</span>
                      </div>
                    </div>
                  </>
                )}
              </CardContent>
            </Card>

            <Card>
              <CardHeader>
                <CardTitle>Stream</CardTitle>
                <CardDescription>Generate data to ingest</CardDescription>
              </CardHeader>
              <CardContent className="space-y-3">
                <div className="space-y-2">
                  <Label htmlFor="stream-source">Source</Label>
                  <Select value={streamType} onValueChange={(v) => setStreamType(v as StreamSourceType)}>
                    <SelectTrigger id="stream-source" className="w-full">
                      <SelectValue placeholder="Select source" />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem value="uniform">Uniform</SelectItem>
                      <SelectItem value="zipfian">Zipfian</SelectItem>
                      <SelectItem value="sequential">Sequential</SelectItem>
                    </SelectContent>
                  </Select>
                </div>

                <div className="space-y-2">
                  <Label htmlFor="stream-count">Items (N)</Label>
                  <Input
                    id="stream-count"
                    type="number"
                    min={0}
                    max={MAX_ITEMS}
                    step={1}
                    value={streamCount}
                    onChange={(e) => setStreamCount(Number(e.target.value))}
                  />
                </div>

                <div className="space-y-2">
                  <Label htmlFor="stream-seed">Seed</Label>
                  <Input
                    id="stream-seed"
                    type="number"
                    step={1}
                    value={streamSeed}
                    onChange={(e) => setStreamSeed(Number(e.target.value))}
                  />
                </div>

                <CardFooter>
                  <Button onClick={handleRun} className="w-full">
                    <Play className="h-4 w-4 mr-2" />
                    Run sketch
                  </Button>
                </CardFooter>
              </CardContent>
            </Card>
          </div>
        </aside>

        {/* Right: Plots */}
        <main className="flex-1 overflow-y-auto p-6">
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
            {/* Error overlay plot */}
            <Card>
              <CardHeader className="flex flex-row items-center justify-between">
                <div>
                  <CardTitle>Empirical vs Theoretical Error</CardTitle>
                  <CardDescription>
                    {isHll
                      ? "Relative cardinality error (%) vs 1.04/√m standard-error bound"
                      : "Over-count stays under the ε·N bound line"}
                  </CardDescription>
                </div>
                <div className="flex items-center gap-1">
                  <span className="text-[10px] bg-primary/10 text-primary px-2 py-0.5 rounded">
                    {isHll ? "Rel error %" : "Measured max over-count"}
                  </span>
                  <span className="text-[10px] bg-destructive/10 text-destructive px-2 py-0.5 rounded">
                    {isHll ? "1.04/√m %" : "Bound (ε·N)"}
                  </span>
                </div>
              </CardHeader>
              <CardContent>
                <div className="h-64 w-full">
                  <ResponsiveContainer width="100%" height="100%">
                    {isHll ? (
                      <LineChart
                        data={
                          hllSeries.length > 0
                            ? hllSeries
                            : [{ step: "0", relErrorPct: 0, boundPct: Number((hllStdErr * 100).toFixed(2)) }]
                        }
                      >
                        <CartesianGrid strokeDasharray="3 3" className="stroke-muted" />
                        <XAxis dataKey="step" />
                        <YAxis label={{ value: "Error %", angle: -90, position: "insideLeft" }} />
                        <Tooltip />
                        <Line type="monotone" dataKey="relErrorPct" stroke="var(--primary)" strokeWidth={2} dot={false} />
                        <Line type="monotone" dataKey="boundPct" stroke="var(--destructive)" strokeWidth={2} strokeDasharray="4 4" dot={false} />
                      </LineChart>
                    ) : (
                      <LineChart
                        data={[
                          { name: "Start", measured: 0, bound: predictedError },
                          { name: "End", measured: measuredError, bound: predictedError },
                        ]}
                      >
                        <CartesianGrid strokeDasharray="3 3" className="stroke-muted" />
                        <XAxis dataKey="name" />
                        <YAxis label={{ value: "Error count", angle: -90, position: "insideLeft" }} />
                        <Tooltip />
                        <Line type="monotone" dataKey="measured" stroke="var(--primary)" strokeWidth={2} dot={false} />
                        <Line type="monotone" dataKey="bound" stroke="var(--destructive)" strokeWidth={2} strokeDasharray="4 4" dot={false} />
                      </LineChart>
                    )}
                  </ResponsiveContainer>
                </div>
              </CardContent>
            </Card>

            {/* Memory vs exact plot */}
            <Card>
              <CardHeader className="flex flex-row items-center justify-between">
                <div>
                  <CardTitle>Memory vs Exact Baseline</CardTitle>
                  <CardDescription>
                    Modeled sketch vs key+counter baseline (16 B/distinct)
                  </CardDescription>
                </div>
              </CardHeader>
              <CardContent>
                <div className="h-64 w-full">
                  <ResponsiveContainer width="100%" height="100%">
                    <BarChart
                      data={[
                        { name: "Sketch", value: Number(sketchBytes) },
                        { name: "Exact", value: Number(exactBytes) },
                      ]}
                    >
                      <CartesianGrid strokeDasharray="3 3" className="stroke-muted" />
                      <XAxis dataKey="name" />
                      <YAxis label={{ value: "Bytes", angle: -90, position: "insideLeft" }} />
                      <Tooltip />
                      <Bar dataKey="value" fill="var(--primary)" radius={[4, 4, 0, 0]} />
                    </BarChart>
                  </ResponsiveContainer>
                </div>
              </CardContent>
            </Card>
          </div>

          <Separator className="my-6" />

          {/* Stats row */}
          <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
            <Card>
              <CardHeader>
                <CardTitle>Items ingested</CardTitle>
                <CardDescription>{totalIngested.toLocaleString()} keys streamed</CardDescription>
              </CardHeader>
            </Card>
            <Card>
              <CardHeader>
                <CardTitle>Distinct keys</CardTitle>
                <CardDescription>{distinctCount.toLocaleString()} unique keys</CardDescription>
              </CardHeader>
            </Card>
            <Card>
              <CardHeader>
                <CardTitle>{isHll ? "Relative error" : "Max over-count"}</CardTitle>
                <CardDescription>
                  {isHll
                    ? `${measuredError.toFixed(2)}% (est ${Math.round(hllEstimate).toLocaleString()} · σ ${predictedError.toFixed(2)}%${sketchType === "hllpp" ? ` · ${hllSparse ? "sparse" : "dense"}` : ""})`
                    : `${measuredError} (bound: ${predictedError.toFixed(0)})`}
                </CardDescription>
              </CardHeader>
            </Card>
          </div>

          <Separator className="my-6" />

          {/* Inspect view */}
          <Card>
            <CardHeader>
              <CardTitle>Sketch Internals</CardTitle>
              <CardDescription>
                {isHll
                  ? "Non-zero register rank (ρ) histogram across m = 2^p registers."
                  : "Counter cell heatmap (row × width). Hover a cell to see its value."}
              </CardDescription>
            </CardHeader>
            <CardContent>
              {isHll ? (
                hllHist.length > 0 ? (
                  <div className="h-56 w-full">
                    <ResponsiveContainer width="100%" height="100%">
                      <BarChart data={hllHist}>
                        <CartesianGrid strokeDasharray="3 3" className="stroke-muted" />
                        <XAxis dataKey="rho" label={{ value: "ρ (rank)", position: "insideBottom", offset: -4 }} />
                        <YAxis />
                        <Tooltip />
                        <Bar dataKey="count" fill="var(--primary)" radius={[4, 4, 0, 0]} />
                      </BarChart>
                    </ResponsiveContainer>
                  </div>
                ) : (
                  <p className="text-sm text-muted-foreground">Run the sketch to inspect registers.</p>
                )
              ) : inspect ? (
                <div className="overflow-x-auto">
                  <div
                    className="inline-grid gap-0.5 p-2 bg-border rounded"
                    style={{
                      gridTemplateColumns: `repeat(${inspect.cols}, minmax(0, 1fr))`,
                    }}
                  >
                    {inspect.cells.map(({ row, col, value }) => (
                      <div
                        key={`${row}-${col}`}
                        className={`h-12 w-12 rounded-sm transition-all duration-100 ${
                          value > BigInt(0) ? "bg-primary/20" : "bg-muted"
                        }`}
                        style={
                          value > BigInt(0) && inspect.max > BigInt(0)
                            ? {
                                opacity:
                                  0.25 +
                                  0.75 *
                                    (Number(value) / Number(inspect.max)),
                              }
                            : undefined
                        }
                        title={`cell[${row}][${col}] = ${value.toString()}`}
                      />
                    ))}
                  </div>
                  <p className="text-xs text-muted-foreground mt-2">
                    Showing {inspect.rows}×{inspect.cols} cells of {inspect.depth}
                    ×{inspect.width} table. Darker = higher count.
                  </p>
                </div>
              ) : (
                <p className="text-sm text-muted-foreground">Run the sketch to inspect cells.</p>
              )}
            </CardContent>
          </Card>
        </main>
      </div>
    </div>
  );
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

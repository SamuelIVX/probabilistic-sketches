"use client";

import * as React from "react";
import { Play } from "lucide-react";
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
import { CmsDimensions } from "@/lib/cms-dimensions";
import {
  BucketChoice,
  HllBackendChoice,
  MAX_ITEMS,
  ScaleChoice,
  sketches,
  SketchValue,
  StreamSourceType,
} from "@/lib/dashboard-runners";

interface ControlRailProps {
  sketchType: SketchValue;
  onSketchChange: (next: SketchValue) => void;
  epsilon: number;
  setEpsilon: (v: number) => void;
  delta: number;
  setDelta: (v: number) => void;
  topK: number;
  setTopK: (v: number) => void;
  dims: CmsDimensions;
  hllPrecision: number;
  setHllPrecision: (v: number) => void;
  hllBackend: HllBackendChoice;
  setHllBackend: (v: HllBackendChoice) => void;
  hllM: number;
  hllStdErr: number;
  tdCompression: number;
  setTdCompression: (v: number) => void;
  tdScale: ScaleChoice;
  setTdScale: (v: ScaleChoice) => void;
  fpRate: number;
  setFpRate: (v: number) => void;
  cuckooBucketSize: BucketChoice;
  setCuckooBucketSize: (v: BucketChoice) => void;
  streamType: StreamSourceType;
  setStreamType: (v: StreamSourceType) => void;
  streamCount: number;
  setStreamCount: (v: number) => void;
  streamSeed: number;
  setStreamSeed: (v: number) => void;
  onRun: () => void;
}

export function ControlRail({
  sketchType,
  onSketchChange,
  epsilon,
  setEpsilon,
  delta,
  setDelta,
  topK,
  setTopK,
  dims,
  hllPrecision,
  setHllPrecision,
  hllBackend,
  setHllBackend,
  hllM,
  hllStdErr,
  tdCompression,
  setTdCompression,
  tdScale,
  setTdScale,
  fpRate,
  setFpRate,
  cuckooBucketSize,
  setCuckooBucketSize,
  streamType,
  setStreamType,
  streamCount,
  setStreamCount,
  streamSeed,
  setStreamSeed,
  onRun,
}: ControlRailProps) {
  const isHll = sketchType === "hll" || sketchType === "hllpp";
  const isTdigest = sketchType === "tdigest";
  const isFilter = sketchType === "bloom" || sketchType === "cbf" || sketchType === "cuckoo";
  const activeSketchMeta = sketches.find((s) => s.value === sketchType)!;

  return (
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
          <Select value={sketchType} onValueChange={(v) => onSketchChange(v as SketchValue)}>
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

          <Button onClick={onRun} className="mt-2 w-full">
            <Play className="mr-2 h-3.5 w-3.5" />
            Run sketch
          </Button>
        </section>
      </div>
    </aside>
  );
}

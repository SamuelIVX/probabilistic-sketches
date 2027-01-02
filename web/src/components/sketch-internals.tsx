"use client";

import * as React from "react";
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import { SketchTooltip } from "@/components/sketch-tooltip";
import {
  FilterChartState,
  FilterSpecItem,
  HeavyHitterRow,
  RunMeta,
} from "@/lib/dashboard-runners";

interface CmsInspectGrid {
  rows: number;
  cols: number;
  cells: Array<{ row: number; col: number; value: bigint }>;
  max: bigint;
  depth: number;
  width: number;
}

interface SketchInternalsProps {
  isFilter: boolean;
  isTdigest: boolean;
  isHll: boolean;
  filterSpecs: FilterSpecItem[];
  filterChart: FilterChartState | null;
  tdCentroids: Array<{ mean: string; weight: number }>;
  hllHist: Array<{ rho: string; count: number; sharePct: number }>;
  hllM: number;
  inspect: CmsInspectGrid | null;
  heavyHitters: HeavyHitterRow[];
  runMeta: RunMeta | null;
  topK: number;
  hoveredCell: { row: number; col: number; value: bigint } | null;
  setHoveredCell: (cell: { row: number; col: number; value: bigint } | null) => void;
}

export function SketchInternals({
  isFilter,
  isTdigest,
  isHll,
  filterSpecs,
  filterChart,
  tdCentroids,
  hllHist,
  hllM,
  inspect,
  heavyHitters,
  runMeta,
  topK,
  hoveredCell,
  setHoveredCell,
}: SketchInternalsProps) {
  return (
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
        {inspect && (
          <span className="font-mono text-[11px] tabular-nums text-muted-foreground">
            {`${inspect.rows}×${inspect.cols} of ${inspect.depth}×${inspect.width}`}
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
                              filterChart.data.find((d) => d.label === String(label))?.note ?? null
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
          <p className="text-sm text-muted-foreground">Run the sketch to inspect centroids.</p>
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
          <p className="text-sm text-muted-foreground">Run the sketch to inspect registers.</p>
        )
      ) : inspect ? (
        <div className="grid grid-cols-1 items-stretch gap-6 lg:grid-cols-[minmax(0,1fr)_320px]">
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
                  const isHovered = hoveredCell?.row === row && hoveredCell?.col === col;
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
                      <td className="py-1.5 text-muted-foreground tabular-nums">{row.rank}</td>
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
                {(runMeta?.topK ?? topK) === 0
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
  );
}

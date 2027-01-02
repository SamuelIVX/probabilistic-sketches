"use client";

import * as React from "react";

interface TooltipEntry {
  name?: string;
  dataKey?: string | number;
  value?: number | string;
  color?: string;
}

interface SketchTooltipProps {
  active?: boolean;
  label?: string | number;
  payload?: TooltipEntry[];
  labelPrefix?: string;
  valueFormatter?: (value: number | string, entry: TooltipEntry) => string;
  nameFormatter?: (entry: TooltipEntry) => string;
  note?: (payload: TooltipEntry[], label?: string | number) => string | null;
}

/** Theme-aware custom Recharts tooltip using popover tokens and tabular mono numerals. */
export function SketchTooltip({
  active,
  label,
  payload,
  labelPrefix,
  valueFormatter,
  nameFormatter,
  note,
}: SketchTooltipProps) {
  if (!active || !payload || payload.length === 0) {
    return null;
  }

  const footerNote = note ? note(payload, label) : null;

  return (
    <div className="min-w-[168px] rounded-lg border border-border bg-popover px-3 py-2.5 text-popover-foreground shadow-sm">
      {label !== undefined && label !== "" && (
        <p className="mb-1.5 border-b border-border pb-1 font-mono text-[11px] font-medium text-muted-foreground">
          {labelPrefix ? `${labelPrefix} ${label}` : label}
        </p>
      )}
      <div className="space-y-1">
        {payload.map((entry, idx) => {
          const displayName = nameFormatter
            ? nameFormatter(entry)
            : String(entry.name ?? entry.dataKey ?? "Value");
          const displayValue =
            entry.value === undefined
              ? "—"
              : valueFormatter
                ? valueFormatter(entry.value, entry)
                : String(entry.value);
          return (
            <div key={`${String(entry.dataKey ?? idx)}-${idx}`} className="flex items-center justify-between gap-4 text-xs">
              <span className="flex items-center gap-1.5 text-muted-foreground">
                <span
                  className="h-2 w-2 shrink-0 rounded-full"
                  style={{ backgroundColor: entry.color || "var(--primary)" }}
                />
                <span>{displayName}</span>
              </span>
              <span className="font-mono font-medium tabular-nums text-foreground">
                {displayValue}
              </span>
            </div>
          );
        })}
      </div>
      {footerNote && (
        <p className="mt-1.5 border-t border-border pt-1 font-mono text-[10px] leading-snug text-muted-foreground">
          {footerNote}
        </p>
      )}
    </div>
  );
}

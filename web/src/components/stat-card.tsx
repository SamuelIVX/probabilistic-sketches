"use client";

import * as React from "react";
import { cn } from "@/lib/utils";

interface StatCardProps {
  label: string;
  value: string;
  detail: string;
  tone?: "default" | "accent" | "bound";
}

export function StatCard({ label, value, detail, tone = "default" }: StatCardProps) {
  return (
    <div className="rounded-xl border border-border bg-card px-5 py-4">
      <p className="text-xs font-medium text-muted-foreground">{label}</p>
      <p
        className={cn(
          "mt-1.5 font-mono text-2xl font-medium tracking-tight tabular-nums",
          tone === "accent" && "text-primary",
          tone === "bound" && "text-bound",
          tone === "default" && "text-foreground",
        )}
      >
        {value}
      </p>
      <p className="mt-1 font-mono text-[11px] text-muted-foreground tabular-nums">{detail}</p>
    </div>
  );
}

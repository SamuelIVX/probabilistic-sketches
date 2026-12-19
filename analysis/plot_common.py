"""Shared CSV validation and variance-band overlay helpers for sketch plots."""

from __future__ import annotations

import csv
import math
import sys
from pathlib import Path

REQUIRED_COLUMNS = [
    "sketch",
    "config",
    "seed",
    "trial",
    "predicted_error",
    "measured_error",
    "failure_load",
    "size_bytes",
    "exact_size_bytes",
    "ops_count",
    "wallclock_ns",
    "exact_wallclock_ns",
]


def load_rows(csv_path: Path) -> list[dict[str, str]]:
    """Load and validate a sweep CSV, exiting non-zero on missing/empty/schema mismatch."""
    if not csv_path.exists() or not csv_path.is_file():
        print(f"error: CSV file not found: {csv_path}", file=sys.stderr)
        sys.exit(2)
    with csv_path.open("r", encoding="utf-8", newline="") as fh:
        reader = csv.DictReader(fh)
        if reader.fieldnames != REQUIRED_COLUMNS:
            print(
                f"error: invalid CSV schema in {csv_path}: expected {REQUIRED_COLUMNS}, got {reader.fieldnames}",
                file=sys.stderr,
            )
            sys.exit(2)
        rows = []
        for idx, row in enumerate(reader, start=2):
            if None in row or any(v is None for v in row.values()):
                print(
                    f"error: malformed CSV row {idx} in {csv_path}: expected {len(REQUIRED_COLUMNS)} columns",
                    file=sys.stderr,
                )
                sys.exit(2)
            rows.append(row)
    if not rows:
        print(f"error: CSV file is empty: {csv_path}", file=sys.stderr)
        sys.exit(2)
    return rows


def parse_config(config: str) -> dict[str, str]:
    """Parse semicolon-delimited key=value pairs from the CSV config column."""
    result: dict[str, str] = {}
    for part in config.split(";"):
        if "=" in part:
            k, v = part.split("=", 1)
            result[k] = v
    return result


def mean_and_std(values: list[float]) -> tuple[float, float]:
    """Return (mean, sample_std) for a non-empty list of finite floats."""
    n = len(values)
    mean = sum(values) / n
    if n < 2:
        return mean, 0.0
    var = sum((v - mean) ** 2 for v in values) / (n - 1)
    return mean, math.sqrt(var)


def overlay(
    ax,
    xs,
    measured_means,
    measured_stds,
    predicted,
    label_measured: str,
    label_predicted: str,
    band_label: str = "±1σ band",
):
    """Plot empirical mean with a shaded variance band overlaid on the prediction curve."""
    lower = [m - s for m, s in zip(measured_means, measured_stds)]
    upper = [m + s for m, s in zip(measured_means, measured_stds)]
    ax.plot(xs, measured_means, marker="o", label=label_measured)
    ax.fill_between(xs, lower, upper, alpha=0.2, label=f"{label_measured} ({band_label})")
    ax.plot(xs, predicted, linestyle="--", linewidth=2, label=label_predicted)
    ax.legend()

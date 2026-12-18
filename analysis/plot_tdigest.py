"""Plot t-digest rank error with variance band against equal-memory fixed-width histogram."""

from __future__ import annotations

import sys
from collections import defaultdict
from pathlib import Path

from plot_common import load_rows, mean_and_std, overlay, parse_config


def main() -> None:
    csv_path = Path(sys.argv[1]) if len(sys.argv) >= 2 else Path("results/tdigest.csv")
    out_path = Path(sys.argv[2]) if len(sys.argv) >= 3 else Path("results/tdigest.png")
    rows = load_rows(csv_path)

    import matplotlib.pyplot as plt  # noqa: PLC0415

    td_by_q: dict[float, list[float]] = defaultdict(list)
    hist_by_q: dict[float, list[float]] = defaultdict(list)
    for row in rows:
        cfg = parse_config(row["config"])
        q = float(cfg["q"])
        err = float(row["measured_error"])
        if row["sketch"] == "tdigest":
            td_by_q[q].append(err)
        elif row["sketch"] == "histogram":
            hist_by_q[q].append(err)

    qs = sorted(td_by_q.keys())
    x_idx = list(range(len(qs)))
    td_means, td_stds = zip(*(mean_and_std(td_by_q[q]) for q in qs))
    hist_means = [mean_and_std(hist_by_q[q])[0] if hist_by_q[q] else 0.0 for q in qs]

    fig, ax = plt.subplots(figsize=(8, 5))
    overlay(
        ax,
        x_idx,
        list(td_means),
        list(td_stds),
        hist_means,
        "t-digest rank error",
        "Equal-memory histogram rank error",
    )
    ax.set_xticks(x_idx)
    ax.set_xticklabels([f"q={q}" for q in qs])
    ax.set_ylabel("|exactCdf(est) - q|")
    ax.set_title("t-digest vs Equal-Memory Histogram Rank Error")
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

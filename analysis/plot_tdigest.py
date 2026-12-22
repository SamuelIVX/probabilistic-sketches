"""Plot t-digest rank error per (delta, dist, q) against equal-memory fixed-width histogram."""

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

    td_by_cell: dict[tuple[str, str, float], list[float]] = defaultdict(list)
    hist_by_cell: dict[tuple[str, str, float], list[float]] = defaultdict(list)
    for row in rows:
        cfg = parse_config(row["config"])
        cell = (cfg.get("delta", ""), cfg.get("dist", ""), float(cfg["q"]))
        err = float(row["measured_error"])
        if row["sketch"] == "tdigest":
            td_by_cell[cell].append(err)
        elif row["sketch"] == "histogram":
            hist_by_cell[cell].append(err)

    deltas = sorted({d for d, _, _ in td_by_cell}, key=lambda s: float(s) if s else 0.0)
    dists = sorted({dist for _, dist, _ in td_by_cell})
    nrows, ncols = len(deltas), len(dists)
    fig, axes = plt.subplots(
        nrows, ncols, figsize=(5.2 * ncols, 3.6 * nrows), squeeze=False
    )
    legend_handles = None
    legend_labels = None
    for r, delta in enumerate(deltas):
        for c, dist in enumerate(dists):
            ax = axes[r][c]
            if (delta, dist) not in {(d, di) for d, di, _ in td_by_cell}:
                ax.set_visible(False)
                continue
            qs = sorted(q for d, di, q in td_by_cell if d == delta and di == dist)
            missing = [q for q in qs if not hist_by_cell[(delta, dist, q)]]
            if missing:
                print(
                    f"error: no histogram rows for delta={delta} dist={dist} q={missing}",
                    file=sys.stderr,
                )
                sys.exit(2)
            x_idx = list(range(len(qs)))
            td_means, td_stds = zip(*(mean_and_std(td_by_cell[(delta, dist, q)]) for q in qs))
            hist_means = [mean_and_std(hist_by_cell[(delta, dist, q)])[0] for q in qs]
            overlay(
                ax,
                x_idx,
                list(td_means),
                list(td_stds),
                hist_means,
                "t-digest rank error",
                "Equal-memory offline histogram rank error",
            )
            if legend_handles is None:
                legend_handles, legend_labels = ax.get_legend_handles_labels()
            ax.get_legend().remove()
            ax.set_xticks(x_idx)
            ax.set_xticklabels([f"q={q}" for q in qs])
            if c == 0:
                ax.set_ylabel("Rank-interval error")
            ax.set_title(f"δ={delta}, dist={dist}")

    if legend_handles:
        fig.legend(
            legend_handles,
            legend_labels,
            loc="upper center",
            ncol=3,
            frameon=False,
            fontsize=10,
            bbox_to_anchor=(0.5, 1.0),
        )
    fig.tight_layout(rect=(0, 0, 1, 0.965))
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

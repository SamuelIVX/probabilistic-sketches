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

    pairs = sorted({(d, dist) for d, dist, _ in td_by_cell})
    fig, axes = plt.subplots(1, len(pairs), figsize=(6 * len(pairs), 5), squeeze=False)
    for ax, (delta, dist) in zip(axes[0], pairs):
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
        ax.set_xticks(x_idx)
        ax.set_xticklabels([f"q={q}" for q in qs])
        ax.set_ylabel("|exactCdf(est) - q|")
        ax.set_title(f"δ={delta}, dist={dist}")

    fig.tight_layout()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

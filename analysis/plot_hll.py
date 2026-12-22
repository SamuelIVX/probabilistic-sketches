"""Plot HyperLogLog empirical std-dev of relative error against predicted 1.04/sqrt(m) / LC SE."""

from __future__ import annotations

import math
import sys
from collections import defaultdict
from pathlib import Path

from plot_common import load_rows, mean_and_std, overlay, parse_config


def main() -> None:
    csv_path = Path(sys.argv[1]) if len(sys.argv) >= 2 else Path("results/hll.csv")
    out_path = Path(sys.argv[2]) if len(sys.argv) >= 3 else Path("results/hll.png")
    rows = load_rows(csv_path)

    import matplotlib.pyplot as plt  # noqa: PLC0415

    groups: dict[tuple[int, int, str, str], list[tuple[float, float]]] = defaultdict(list)
    for row in rows:
        cfg = parse_config(row["config"])
        variant = cfg.get("variant", "hll")
        key = (int(cfg["p"]), int(cfg["n"]), cfg.get("regime", "hll"), variant)
        groups[key].append((float(row["measured_error"]), float(row["predicted_error"])))

    regimes = ["hll", "linear_counting", "transition"]
    present_regimes = [r for r in regimes if any(k[2] == r for k in groups)] or sorted(
        {k[2] for k in groups}
    )

    fig, axes = plt.subplots(
        1, len(present_regimes), figsize=(6 * len(present_regimes), 5), squeeze=False
    )
    for ax, regime in zip(axes[0], present_regimes):
        cells = sorted(k for k in groups if k[2] == regime)
        xs = list(range(len(cells)))
        labels = [
            f"{v} p={p},n={n}" if v != "hll" else f"p={p},n={n}" for p, n, _, v in cells
        ]
        emp_sigmas: list[float] = []
        band_half: list[float] = []
        preds: list[float] = []
        for cell in cells:
            vals = groups[cell]
            errs = [e for e, _ in vals]
            _, sigma = mean_and_std(errs)
            hw = 2.576 * sigma / math.sqrt(max(1.0, 2.0 * (len(errs) - 1)))
            pred = vals[0][1]
            emp_sigmas.append(sigma)
            band_half.append(hw)
            preds.append(pred)

        pred_label = (
            "Predicted 1.04/√m"
            if regime == "hll"
            else ("Predicted LC SE" if regime == "linear_counting" else "Mixed-regime reference")
        )
        overlay(
            ax,
            xs,
            emp_sigmas,
            band_half,
            preds,
            "Empirical σ(rel error)",
            pred_label,
            band_label="99% CI band",
        )
        ax.set_xticks(xs)
        ax.set_xticklabels(labels, rotation=45, ha="right", fontsize=7)
        ax.set_ylabel("Standard deviation of relative error")
        title = f"HLL regime: {regime}"
        if regime == "transition":
            title += " (mixed HLL/LC)"
        ax.set_title(title)
        ax.set_yscale("log")

    fig.tight_layout()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

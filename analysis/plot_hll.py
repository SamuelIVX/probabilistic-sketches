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

    groups: dict[tuple[int, int, str], list[tuple[float, float]]] = defaultdict(list)
    for row in rows:
        cfg = parse_config(row["config"])
        key = (int(cfg["p"]), int(cfg["n"]), cfg.get("regime", "hll"))
        groups[key].append((float(row["measured_error"]), float(row["predicted_error"])))

    ps = sorted({k[0] for k in groups if k[2] == "hll"}) or sorted({k[0] for k in groups})
    emp_sigmas: list[float] = []
    band_half: list[float] = []
    preds: list[float] = []
    for p in ps:
        errs = [e for (gp, _, gr), vals in groups.items() if gp == p and gr == "hll" for e, _ in vals]
        if not errs:
            errs = [e for (gp, _, _), vals in groups.items() if gp == p for e, _ in vals]
        _, sigma = mean_and_std(errs)
        # Approximate 99% chi-square half-width for sample std dev: 2.576 * sigma / sqrt(2*(n-1))
        hw = 2.576 * sigma / math.sqrt(max(1.0, 2.0 * (len(errs) - 1)))
        pred = 1.04 / math.sqrt(1 << p)
        emp_sigmas.append(sigma)
        band_half.append(hw)
        preds.append(pred)

    fig, ax = plt.subplots(figsize=(8, 5))
    overlay(ax, ps, emp_sigmas, band_half, preds, "Empirical σ(rel error)", "Predicted 1.04/√m")
    ax.set_xlabel("Precision p (m = 2^p)")
    ax.set_ylabel("Standard deviation of relative error")
    ax.set_title("HyperLogLog: Empirical σ vs Theoretical 1.04/√m (99% band)")
    ax.set_yscale("log")
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

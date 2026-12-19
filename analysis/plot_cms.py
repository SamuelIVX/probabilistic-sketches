"""Plot Count-Min Sketch empirical over-count distribution against the epsilon*N bound."""

from __future__ import annotations

import math
import sys
from collections import defaultdict
from pathlib import Path

from plot_common import load_rows, mean_and_std, overlay, parse_config


def main() -> None:
    csv_path = Path(sys.argv[1]) if len(sys.argv) >= 2 else Path("results/cms.csv")
    out_path = Path(sys.argv[2]) if len(sys.argv) >= 3 else Path("results/cms.png")
    rows = load_rows(csv_path)

    import matplotlib.pyplot as plt  # noqa: PLC0415

    by_eps: dict[float, list[tuple[float, float, float, float, str]]] = defaultdict(list)
    for row in rows:
        cfg = parse_config(row["config"])
        eps = float(cfg["eps"])
        delta = float(cfg["delta"])
        theta = float(cfg.get("theta", "1.0"))
        by_eps[eps].append(
            (float(row["measured_error"]), float(row["predicted_error"]), delta, theta, cfg.get("key", ""))
        )

    eps_list = sorted(by_eps.keys())
    means: list[float] = []
    stds: list[float] = []
    bounds: list[float] = []
    for eps in eps_list:
        vals = [v[0] for v in by_eps[eps]]
        m, s = mean_and_std(vals)
        means.append(m)
        stds.append(s)
        bounds.append(by_eps[eps][0][1])

    # Report per-key failure rate per (eps, delta, theta, key) against 99% one-sided binomial bound.
    per_key: dict[tuple[float, float, float, str], list[bool]] = defaultdict(list)
    for eps, items in by_eps.items():
        for measured, bound, delta, theta, key in items:
            per_key[(eps, delta, theta, key)].append(measured > bound)
    for (eps, delta, theta, key), fails in sorted(per_key.items()):
        t = len(fails)
        rate = sum(fails) / t
        limit = delta + 3.0 * math.sqrt(delta * (1.0 - delta) / t)
        if rate > limit:
            print(
                f"warning: eps={eps} delta={delta} theta={theta} key={key} "
                f"fail_rate={rate:.4f} > {limit:.4f}"
            )

    fig, ax = plt.subplots(figsize=(8, 5))
    overlay(ax, eps_list, means, stds, bounds, "Empirical over-count", "Bound ε·N")
    ax.set_xscale("log")
    ax.set_yscale("log")
    ax.set_xlabel("ε")
    ax.set_ylabel("Over-count (estimate - exact)")
    ax.set_title("Count-Min Sketch: Empirical Over-Count vs ε·N Bound")
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

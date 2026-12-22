"""Plot Cuckoo filter false-positive rate per (f, alpha) vs load-aware 2b*alpha/2^f and failure load."""

from __future__ import annotations

import math
import sys
from collections import defaultdict
from pathlib import Path

from plot_common import load_rows, mean_and_std, overlay, parse_config


def main() -> None:
    csv_path = Path(sys.argv[1]) if len(sys.argv) >= 2 else Path("results/cuckoo.csv")
    out_path = Path(sys.argv[2]) if len(sys.argv) >= 3 else Path("results/cuckoo.png")
    rows = load_rows(csv_path)

    import matplotlib.pyplot as plt  # noqa: PLC0415

    by_alpha_f: dict[str, dict[int, list[tuple[float, float]]]] = defaultdict(
        lambda: defaultdict(list)
    )
    fail_loads: dict[int, list[float]] = defaultdict(list)
    for row in rows:
        cfg = parse_config(row["config"])
        f = int(cfg["f"])
        alpha = cfg.get("alpha", "unknown")
        by_alpha_f[alpha][f].append((float(row["measured_error"]), float(row["predicted_error"])))
        fl = float(row["failure_load"])
        if not math.isnan(fl):
            fail_loads[f].append(fl)

    alphas = sorted(a for a in by_alpha_f if a != "failure")
    if "failure" in by_alpha_f:
        alphas.append("failure")

    all_fs = sorted({int(parse_config(row["config"])["f"]) for row in rows})
    total_trials: dict[int, int] = defaultdict(int)
    for f, fls in fail_loads.items():
        total_trials[f] = len(fls)

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(14, 6))
    for alpha in alphas:
        by_f = by_alpha_f[alpha]
        fs = sorted(by_f.keys())
        means = [mean_and_std([v[0] for v in by_f[f]])[0] for f in fs]
        stds = [mean_and_std([v[0] for v in by_f[f]])[1] for f in fs]
        preds = [mean_and_std([v[1] for v in by_f[f]])[0] for f in fs]
        counts = ", ".join(
            f"f={f}:{len(by_f.get(f, []))}/{total_trials[f]}"
            if total_trials[f]
            else f"f={f}:{len(by_f.get(f, []))}"
            for f in all_fs
        )
        overlay(
            ax1,
            fs,
            means,
            stds,
            preds,
            f"Measured α={alpha} ({counts})",
            f"Predicted α={alpha}",
        )
        ax1.get_legend().remove()
    handles, labels = ax1.get_legend_handles_labels()
    # Keep only measured line + predicted line entries (drop redundant ±1σ band swatches)
    clean_handles = []
    clean_labels = []
    for h, lbl in zip(handles, labels):
        if "±1σ band" not in lbl:
            clean_handles.append(h)
            clean_labels.append(lbl)
    ax1.legend(
        clean_handles,
        clean_labels,
        loc="upper center",
        bbox_to_anchor=(0.5, -0.15),
        ncol=2,
        fontsize=7.5,
        frameon=False,
    )
    ax1.set_yscale("log")
    ax1.set_xlabel("Fingerprint bits f")
    ax1.set_ylabel("False-positive rate")
    ax1.set_title("Cuckoo Filter: FP Rate per Load Factor α")

    fail_fs = sorted(fail_loads.keys())
    if fail_fs:
        fl_means = [mean_and_std(fail_loads[f])[0] for f in fail_fs]
        fl_stds = [mean_and_std(fail_loads[f])[1] for f in fail_fs]
        ax2.errorbar(fail_fs, fl_means, yerr=fl_stds, marker="o", capsize=4)
        ax2.axhline(0.90, linestyle="--", color="gray", label="0.90 target floor")
        ax2.legend()
    ax2.set_xlabel("Fingerprint bits f")
    ax2.set_ylabel("Failure load factor α")
    ax2.set_title("Achievable Load Factor Before Failure")

    fig.tight_layout()
    fig.subplots_adjust(bottom=0.30)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=150, bbox_inches="tight")


if __name__ == "__main__":
    main()

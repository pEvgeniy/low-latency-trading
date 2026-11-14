"""Visualize per-run latency quantiles; do not pool percentiles across runs."""
import csv
from pathlib import Path
import statistics

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

folder = Path(__file__).resolve().parent
with (folder / "raw/measurements.csv").open(newline="", encoding="utf-8") as f:
    rows = list(csv.DictReader(f))
metrics = ["p50", "p90", "p99", "p999", "p9999", "max"]
labels = ["p50", "p90", "p99", "p99.9", "p99.99", "max"]
fig, axes = plt.subplots(1, 3, figsize=(14, 5.5), sharey=True, constrained_layout=True)
for ax, placement, title in zip(axes, ["different_cores", "smt_siblings", "unpinned"],
                                ["Different physical cores (0 / 2)", "SMT siblings (0 / 1)", "OS placement"]):
    for load, color in [("high", "#b95b35"), ("low", "#2b6b83")]:
        selected = [r for r in rows if r["placement"] == placement and r["load"] == load]
        data = [[int(r[m]) for r in selected] for m in metrics]
        median = [statistics.median(v) for v in data]
        ax.plot(range(6), median, marker="o", color=color, label=load + " load")
        ax.fill_between(range(6), [min(v) for v in data], [max(v) for v in data], color=color, alpha=0.13)
    ax.set_xticks(range(6), labels, rotation=30)
    ax.set_yscale("symlog", linthresh=100)
    ax.set_title(title, fontsize=11)
    ax.grid(axis="y", alpha=0.18)
    ax.spines[["top", "right"]].set_visible(False)
    ax.legend()
axes[0].set_ylabel("Sampled attempt-to-receive latency, ns (symlog)")
fig.suptitle("LLT-005.3 — instrumented SPSC latency\n"
             "10 runs × 10M messages; every eighth sampled. Lines: median per-run quantile; bands: min–max.", fontsize=13)
fig.savefig(folder / "latency-quantiles.png", dpi=160)
fig.savefig(folder / "latency-quantiles.svg")

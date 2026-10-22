"""Plot independent fork medians and paired observations; matplotlib is only needed for plotting."""
import csv
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

folder = Path(__file__).resolve().parent
with (folder / "raw/fork_results.csv").open(newline="", encoding="utf-8") as f:
    rows = list(csv.DictReader(f))
fig, axes = plt.subplots(2, 2, figsize=(11, 8), constrained_layout=True)
panels = [("unpinned", "OS placement / 10M messages"),
          ("different_cores", "Distinct physical cores (CPU 0 / 2) / 10M"),
          ("smt_siblings", "SMT siblings (CPU 0 / 1) / 10M"),
          ("same_logical_cpu", "One logical CPU (0 / 0) / 10K diagnostic")]
colors = ["#335c81", "#c45d30"]
for ax, (placement, title) in zip(axes.flat, panels):
    data = [[float(r["median_million_per_second"]) for r in rows
             if r["placement"] == placement and r["variant"] == variant]
            for variant in ["restricted", "enabled"]]
    boxes = ax.boxplot(data, positions=[0, 1], widths=0.35, whis=(0, 100),
                       patch_artist=True, medianprops={"color": "black", "linewidth": 1.7})
    for box, color in zip(boxes["boxes"], colors):
        box.set(facecolor=color, alpha=0.2)
    for i, (a, b) in enumerate(zip(*data)):
        jitter = (i - 2.5) * 0.025
        ax.plot([jitter, 1 + jitter], [a, b], color="#a2a6ac", linewidth=0.8, alpha=0.8, zorder=1)
        ax.scatter([jitter, 1 + jitter], [a, b], c=colors, s=32, zorder=3)
    ax.set_xticks([0, 1], ["Padding off", "Padding on"])
    ax.set_ylabel("Million validated messages / s")
    ax.set_title(title, fontsize=11)
    ax.set_ylim(bottom=0)
    ax.grid(axis="y", alpha=0.18)
    ax.spines[["top", "right"]].set_visible(False)
fig.suptitle("SPSC padding validation — 6 independent JVM pairs per placement\n"
             "Each point: median of 5 trials; lines connect paired JVM runs. Panel scales differ.", fontsize=13)
fig.savefig(folder / "fork-distributions.png", dpi=160)
fig.savefig(folder / "fork-distributions.svg")

"""Plot the measured JVM runs, without pooling latency samples across JVMs."""
import csv
from pathlib import Path
import statistics
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

BASE = Path(__file__).resolve().parent
rows = list(csv.DictReader((BASE / 'run-001/results.csv').open()))
plt.rcParams.update({'font.family': 'DejaVu Sans', 'font.size': 10,
                     'axes.spines.top': False, 'axes.spines.right': False})
fig, axes = plt.subplots(2, 2, figsize=(12, 7.8), layout='constrained')
for index, scenarios in enumerate([['S1', 'S2', 'S3', 'S4', 'S5', 'S6'], ['C1', 'C2']]):
    selected = [[r for r in rows if r['scenario'] == s] for s in scenarios]
    loss = [100 * sum(int(r['missing']) for r in group) / sum(int(r['count']) for r in group)
            for group in selected]
    bars = axes[index, 0].bar(scenarios, loss, color='#4a7088', width=.6)
    axes[index, 0].bar_label(bars, labels=[f'{v:.3f}%' for v in loss], padding=5)
    axes[index, 0].set_ylim(0, max(loss) * 1.3)
    axes[index, 0].set_ylabel('Missing / sent (%)')
    axes[index, 0].set_title('Buffer matrix: aggregate loss' if index == 0 else 'CPU placement: aggregate loss', loc='left')
    for pos, group in enumerate(selected):
        values = [int(r['p99_ns']) / 1e6 for r in group]
        offsets = [-.16, -.08, 0, .08, .16]
        axes[index, 1].scatter([pos + d for d in offsets], values, color='#4a7088', s=35, alpha=.8)
        median = statistics.median(values)
        axes[index, 1].plot([pos - .28, pos + .28], [median, median], color='#c06534', lw=2)
    axes[index, 1].set_xticks(range(len(scenarios)), scenarios)
    axes[index, 1].set_yscale('log')
    axes[index, 1].set_ylabel('p99 per JVM (ms, log scale)')
    axes[index, 1].set_title('Five independent JVMs; orange = median', loc='left')
    for ax in axes[index]:
        ax.grid(axis='y', alpha=.18)
        ax.set_axisbelow(True)
fig.suptitle('UDP loss and latency on Linux VM — 5 fresh JVMs per configuration', fontsize=15)
fig.supxlabel('S1–S4: 64 / 256 / 1024 / 4096 KiB at 100K/s; S5–S6: 256 / 4096 KiB unpaced\n'
               'C1: sender+receiver on vCPU0; C2: sender0 / receiver2; both 256 KiB, 100K/s', fontsize=10)
fig.savefig(BASE / 'results.png', dpi=160)
fig.savefig(BASE / 'results.svg')

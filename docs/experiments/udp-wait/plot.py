"""Measured receiver CPU cost versus latency; each point is an independent JVM."""
import csv
from pathlib import Path
import statistics
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

BASE = Path(__file__).resolve().parent
rows = list(csv.DictReader((BASE / 'run-001/results.csv').open()))
colors = {'BLOCKING': '#467288', 'SELECTOR': '#c27b36', 'SPIN': '#517c58'}
plt.rcParams.update({'font.family': 'DejaVu Sans', 'font.size': 10,
                     'axes.spines.top': False, 'axes.spines.right': False})
fig, axes = plt.subplots(2, 2, figsize=(11.5, 7.8), layout='constrained')
for col, rate in enumerate([10000, 100000]):
    for mode, color in colors.items():
        selected = [r for r in rows if r['mode'] == mode and int(r['configured_rate']) == rate]
        cpu = [float(r['receiver_cpu_percent']) for r in selected]
        for row, metric in enumerate(['p50_ns', 'p99_ns']):
            latency = [int(r[metric]) / (1000 if row == 0 else 1e6) for r in selected]
            ax = axes[row, col]
            ax.scatter(cpu, latency, color=color, alpha=.65, s=35)
            ax.scatter(statistics.median(cpu), statistics.median(latency), marker='D',
                       color=color, edgecolors='white', s=90, label=mode)
            ax.set_yscale('log')
            ax.set_xlim(0, 105)
            ax.grid(alpha=.18)
            ax.set_xlabel('Receiver CPU (% of one vCPU)')
            ax.set_ylabel('p50 (us, log scale)' if row == 0 else 'p99 (ms, log scale)')
            ax.set_title(f'{rate // 1000}K messages/s — ' + ('p50' if row == 0 else 'p99'), loc='left')
axes[0, 0].legend(frameon=False)
fig.suptitle('UDP wait modes: latency and receiver CPU cost on Linux VM', fontsize=15)
fig.supxlabel('5 fresh JVMs per mode/rate; diamond = median across JVMs\n'
               'Sender vCPU0, receiver vCPU2; Java receive buffer 256 KiB; no loss in all 30 runs', fontsize=10)
fig.savefig(BASE / 'results.png', dpi=160)
fig.savefig(BASE / 'results.svg')

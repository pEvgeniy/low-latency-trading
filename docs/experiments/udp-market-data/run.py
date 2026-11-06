#!/usr/bin/env python3
"""Sequential fresh-JVM runs; build/tests must have finished before invocation."""
import csv
import hashlib
import json
import os
from pathlib import Path
import statistics
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
os.chdir(ROOT)
out = Path(sys.argv[1]).resolve()
out.mkdir(parents=True, exist_ok=False)
raw = out / 'raw'
raw.mkdir()
metadata = {'affinity': 'whole JVM taskset 0,2; workers may migrate within mask; no per-thread pinning',
            'cpu_usage': 'process CPU / run wall, 100% = one logical CPU, includes measurement drain and worker startup/join; excludes warmup',
            'time': time.strftime('%Y-%m-%dT%H:%M:%S%z'), 'hashes': {}}
for pattern in ['trading-orderbook/src/schedulerLab/java/org/hft/experiments/udp/*.java',
                'trading-orderbook/src/schedulerLabTest/java/org/hft/experiments/udp/*.java',
                'trading-orderbook/build/classes/java/schedulerLab/org/hft/experiments/udp/*.class',
                'docs/experiments/udp-market-data/run.py']:
    for p in ROOT.glob(pattern):
        metadata['hashes'][str(p.relative_to(ROOT))] = hashlib.sha256(p.read_bytes()).hexdigest()
for key, cmd in {'kernel': ['uname', '-a'], 'jdk': ['java', '-version'], 'cpu': ['lscpu'],
                 'processes-before': ['ps', '-eo', 'pid,comm,pcpu,args'],
                 'git-status': ['git', 'status', '--short'], 'git-head': ['git', 'rev-parse', 'HEAD']}.items():
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
    (raw / (key + '.txt')).write_text(p.stdout + p.stderr)
(out / 'metadata.json').write_text(json.dumps(metadata, indent=2))
rows = []
for round_no in range(5):
    scenarios = ['A', 'B', 'C']
    scenarios = scenarios[round_no % 3:] + scenarios[:round_no % 3]
    for scenario in scenarios:
        name = f'{round_no + 1}-{scenario}'
        cmd = ['taskset', '-c', '0,2', 'java', '-Xms256m', '-Xmx256m', '-cp',
               'trading-orderbook/build/classes/java/schedulerLab',
               'org.hft.experiments.udp.UdpMarketDataLab', scenario, '100000']
        (raw / (name + '.command.json')).write_text(json.dumps(cmd))
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=75)
        (raw / (name + '.stdout')).write_text(p.stdout)
        (raw / (name + '.stderr')).write_text(p.stderr)
        (raw / (name + '.exit')).write_text(str(p.returncode))
        if p.returncode: raise RuntimeError(name)
        row = next(csv.DictReader(p.stdout.splitlines()))
        row['round'] = round_no + 1
        rows.append(row)
        print(name, 'received', row['received'], 'p99 ns', row['p99_ns'], flush=True)
        time.sleep(1)
for scenario in ['gap', 'tail']:
    cmd = ['taskset', '-c', '0,2', 'java', '-Xms256m', '-Xmx256m', '-cp',
           'trading-orderbook/build/classes/java/schedulerLab',
           'org.hft.experiments.udp.UdpMarketDataLab', scenario, '100000']
    (raw / (scenario + '.command.json')).write_text(json.dumps(cmd))
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=75)
    (raw / (scenario + '.stdout')).write_text(p.stdout)
    (raw / (scenario + '.stderr')).write_text(p.stderr)
    (raw / (scenario + '.exit')).write_text(str(p.returncode))
    if p.returncode: raise RuntimeError(scenario)
    row = next(csv.DictReader(p.stdout.splitlines()))
    row['round'] = 1
    rows.append(row)
    print(scenario, row, flush=True)
with (out / 'results.csv').open('w', newline='') as f:
    w = csv.DictWriter(f, fieldnames=list(rows[0]))
    w.writeheader()
    w.writerows(rows)
summary = {}
for scenario in ['A', 'B', 'C']:
    selected = [r for r in rows if r['scenario'] == scenario]
    summary[scenario] = {k: statistics.median(float(r[k]) for r in selected)
                         for k in selected[0] if k not in ['scenario', 'round']}
(out / 'summary.json').write_text(json.dumps(summary, indent=2))
p = subprocess.run(['ps', '-eo', 'pid,comm,pcpu,args'], capture_output=True, text=True, timeout=15)
(raw / 'processes-after.txt').write_text(p.stdout)

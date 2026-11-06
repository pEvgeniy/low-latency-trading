#!/usr/bin/env python3
"""30 sequential fresh JVMs: UDP + TCP NODELAY on/off, each at 10K/100K."""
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
metadata = {'time': time.strftime('%Y-%m-%dT%H:%M:%S%z'),
            'affinity': 'whole JVM taskset 0,2; no per-thread pinning',
            'count': 100000, 'warmup_runs': 2, 'warmup_count': 20000,
            'hashes': {}}
for directory in ['trading-orderbook/src/schedulerLab/java/org/hft/experiments/tcp',
                  'trading-orderbook/src/schedulerLab/java/org/hft/experiments/udp',
                  'trading-orderbook/src/schedulerLabTest/java/org/hft/experiments/tcp',
                  'trading-orderbook/build/classes/java/schedulerLab/org/hft/experiments/tcp',
                  'trading-orderbook/build/classes/java/schedulerLab/org/hft/experiments/udp']:
    for p in sorted((ROOT / directory).glob('*')):
        if p.is_file():
            metadata['hashes'][str(p.relative_to(ROOT))] = hashlib.sha256(p.read_bytes()).hexdigest()
metadata['hashes'][str(Path(__file__).relative_to(ROOT))] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
for key, cmd in {'kernel': ['uname', '-a'], 'jdk': ['java', '-version'], 'cpu': ['lscpu'],
                 'processes-before': ['ps', '-eo', 'pid,comm,pcpu,args'],
                 'git-status': ['git', 'status', '--short'], 'git-head': ['git', 'rev-parse', 'HEAD']}.items():
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
    (raw / (key + '.txt')).write_text(p.stdout + p.stderr)
(out / 'metadata.json').write_text(json.dumps(metadata, indent=2))
rows = []
scenarios = [('udp', rate, '') for rate in [10000, 100000]] + [
    ('tcp', rate, flag) for rate in [10000, 100000] for flag in ['true', 'false']]
for round_no in range(5):
    rotated = scenarios[round_no:] + scenarios[:round_no]
    for transport, rate, flag in rotated:
        name = f'{round_no + 1}-{transport}-{rate}-{flag or "na"}'
        cli = ['org.hft.experiments.udp.UdpMarketDataLab', 'A' if rate == 10000 else 'B', '100000'] if transport == 'udp' else [
            'org.hft.experiments.tcp.TcpMarketDataLab', str(rate), '100000', flag]
        cmd = ['taskset', '-c', '0,2', 'java', '-Xms256m', '-Xmx256m', '-cp',
               'trading-orderbook/build/classes/java/schedulerLab'] + cli
        (raw / (name + '.command.json')).write_text(json.dumps(cmd))
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=75)
        (raw / (name + '.stdout')).write_text(p.stdout)
        (raw / (name + '.stderr')).write_text(p.stderr)
        (raw / (name + '.exit')).write_text(str(p.returncode))
        if p.returncode:
            raise RuntimeError(name)
        row = next(csv.DictReader(p.stdout.splitlines()))
        row.update(transport=transport, rate=rate, nodelay=flag or 'na', round=round_no + 1)
        rows.append(row)
        print(name, 'received', row['received'], 'p99 ns', row['p99_ns'], flush=True)
        time.sleep(1)
fields = list(dict.fromkeys(k for row in rows for k in row))
with (out / 'results.csv').open('w', newline='') as f:
    writer = csv.DictWriter(f, fieldnames=fields)
    writer.writeheader()
    writer.writerows(rows)
summary = {}
for transport, rate, flag in scenarios:
    selected = [r for r in rows if r['transport'] == transport and r['rate'] == rate and r['nodelay'] == (flag or 'na')]
    summary[f'{transport}-{rate}-{flag or "na"}'] = {
        k: {'median': statistics.median(float(r[k]) for r in selected),
            'min': min(float(r[k]) for r in selected), 'max': max(float(r[k]) for r in selected)}
        for k in ['received', 'missing', 'send_msg_s', 'receive_msg_s', 'p50_ns', 'p99_ns', 'p999_ns', 'max_ns', 'process_cpu_percent']}
(out / 'summary.json').write_text(json.dumps(summary, indent=2))
p = subprocess.run(['ps', '-eo', 'pid,comm,pcpu,args'], capture_output=True, text=True, timeout=15)
(raw / 'processes-after.txt').write_text(p.stdout)

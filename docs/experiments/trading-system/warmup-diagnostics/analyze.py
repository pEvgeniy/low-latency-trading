"""Measured-only owner samples, compilation/deoptimization timeline and CPU counters."""
from collections import Counter
from datetime import datetime
import csv
import json
from pathlib import Path
import re
import sys


def stamp(s):
    return datetime.fromisoformat(s.replace('Z', '+00:00')).timestamp()


def duration(s):
    if not s:
        return 0
    m = re.fullmatch(r'PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?', s)
    return sum(float(x or 0) * scale for x, scale in zip(m.groups(), [3600, 60, 1]))


def method(m):
    return m['type']['name'] + '.' + m['name']


def main():
    fork = Path(sys.argv[1])
    events = json.loads((fork / 'events.json').read_text())['recording']['events']
    markers = sorted([e['values'] for e in events if e['type'] == 'org.hft.BenchmarkMeasurement'], key=lambda p: stamp(p['startTime']))
    assert len(markers) == 8
    timed = [(e, stamp(e['values']['startTime'])) for e in events]
    timeline, results = [], []
    for e, t in timed:
        if e['type'] == 'jdk.Compilation':
            v = e['values']
            timeline.append(dict(start_seconds=t - stamp(markers[0]['startTime']), duration_ms=duration(v['duration']) * 1000,
                                 method=method(v['method']), level=v['compileLevel'], compiler=v['compiler'], osr=v['isOsr']))
    for p in markers:
        start = stamp(p['startTime']); end = start + duration(p['duration'])
        leaf, business, categories, deopts, compilers = Counter(), Counter(), Counter(), Counter(), Counter()
        total = 0
        for e, t in timed:
            if not start <= t <= end:
                continue
            v = e['values']
            if e['type'] in ['jdk.ExecutionSample', 'jdk.NativeMethodSample']:
                if v['sampledThread']['javaThreadId'] != p['eventThread']['javaThreadId']:
                    continue
                frames = (v.get('stackTrace') or {}).get('frames', [])
                if not frames:
                    continue
                total += 1
                methods = [method(f['method']) for f in frames]
                leaf[methods[0]] += 1
                for m in methods:
                    if m.startswith('org/hft/'):
                        business[m] += 1
                        break
                category = 'other'
                for target, label in [('org/hft/orders/OrderLifecycleTracker.copy', 'tracker.copy'),
                                      ('org/hft/risk/PreTradeRiskManager.commit', 'risk.commit'),
                                      ('org/hft/risk/PreTradeRiskManager.calculate', 'risk.calculate')]:
                    if target in methods:
                        category = label
                        break
                categories[category] += 1
            elif e['type'] == 'jdk.Deoptimization' and v['eventThread']['javaThreadId'] == p['eventThread']['javaThreadId']:
                deopts[method(v['method']) + ':' + v['reason'] + ':' + v['action']] += 1
            elif e['type'] == 'jdk.Compilation':
                compilers[v['compiler']] += 1
        properties = dict(line.split('=', 1) for line in (fork / p['run'] / 'summary.properties').read_text().splitlines()
                          if line and not line.startswith('#') and '=' in line)
        with (fork / p['run'] / 'windows.csv').open() as f:
            windows = list(csv.DictReader(f))
        row = dict(run=p['run'], elapsed_ms=p['measuredElapsedNanos'] / 1e6, owner_cpu_ms=p['ownerCpuNanos'] / 1e6,
                   owner_cpu_fraction=p['ownerCpuNanos'] / p['measuredElapsedNanos'], gc_reported_ms=int(properties['gcCollectionMillis']),
                   compilation_ms=sum(int(w['compilation_millis']) for w in windows), samples=total,
                   top_leaf=leaf.most_common(8), first_business=business.most_common(8), categories=categories,
                   deoptimizations=deopts.most_common(), compilations_started=compilers)
        results.append(row)
    with (fork / 'compilations.csv').open('w', newline='') as f:
        writer = csv.DictWriter(f, fieldnames=list(timeline[0])); writer.writeheader(); writer.writerows(timeline)
    (fork / 'analysis.json').write_text(json.dumps(dict(phases=results,
        caveat='Measured owner sampling estimates; no exact per-method CPU time or causal JIT claim.'), indent=2))
    for r in results:
        print(json.dumps({k: r[k] for k in ['run', 'elapsed_ms', 'owner_cpu_ms', 'owner_cpu_fraction', 'gc_reported_ms',
                                           'compilation_ms', 'samples', 'top_leaf', 'categories']}))


if __name__ == '__main__':
    main()
